package com.github.orgonag.fbclan.core;

import com.github.orgonag.fbclan.session.ProofSigner;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Date;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Login-scoped credentials. Writes may overlap each other and a token renewal. */
final class Membership
{
    static final long RENEW_EARLY_MS = 5 * 60_000L;
    private static final long MAX_LIFETIME_MS = 2 * 3_600_000L + 60_000L; // Allow the proof's clock skew.
    private static final String BASE = Supabase.PROJECT_URL + "/functions/v1/fb-player/";
    private static final MediaType TEXT = MediaType.parse("text/plain; charset=utf-8");
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final MediaType PNG = MediaType.parse("image/png");
    private final transient Set<Call> pending = ConcurrentHashMap.newKeySet();
    private transient volatile ProofSigner signer;
    transient volatile String token;
    private volatile boolean closed;
    private volatile Date refusedAt; // The server's time on the last refused proof.
    volatile long expiresMs;

    long skewMs()
    {
        ProofSigner proofs = signer;
        return proofs == null ? 0 : proofs.skewMs();
    }

    void clearToken()
    {
        token = null;
        expiresMs = 0;
        pending.forEach(Call::cancel);
    }

    void close()
    {
        closed = true;
        clearToken();
    }

    // Null indicates a temporary outage. Neither credentials nor server errors are logged.
    Clan.Status check(OkHttpClient http, String name)
    {
        if (closed) return null;
        try
        {
            if (signer == null) signer = new ProofSigner();
            if (System.currentTimeMillis() >= expiresMs) token = null; // Slept through the renewal, or the clock moved.
            ApiResult result = login(http, name);
            // A wrong PC clock fails every proof, and a lost renewal reply leaves a token the server
            // has replaced. Sign in once more, on the server's time.
            if (result.getHttpStatus() == 401 && (signer.adjust(refusedAt) || token != null))
            {
                token = null;
                result = login(http, name);
            }
            if (result.getHttpStatus() == 403) return Clan.Status.NOT_MEMBER;
            if (result.getHttpStatus() == 401) return Clan.Status.ERROR;
            if (result.getHttpStatus() == 410) return Clan.Status.UPDATE; // This version's backend is gone.
            JsonObject body = result.object();
            if (closed || !result.delivered() || body == null || body.size() != 2
                || !body.getAsJsonPrimitive("token").isString() || !body.getAsJsonPrimitive("expiresMs").isNumber()) return null;
            String next = body.get("token").getAsString();
            long expiry = body.get("expiresMs").getAsLong() - signer.skewMs(); // On this computer's clock.
            long remaining = expiry - System.currentTimeMillis();
            if (!next.matches("[0-9a-f]{64}") || remaining <= RENEW_EARLY_MS || remaining > MAX_LIFETIME_MS) return null;
            expiresMs = expiry;
            token = next;
            return Clan.Status.MEMBER;
        }
        catch (GeneralSecurityException | IOException | RuntimeException ignored)
        {
            return null;
        }
    }

    private ApiResult login(OkHttpClient http, String name) throws GeneralSecurityException, IOException
    {
        String bearer = token;
        return bearer == null
            ? post(http, "enroll", null, RequestBody.create(TEXT, name), null, signer.enroll(name))
            : post(http, "renew", bearer, RequestBody.create(TEXT, ""), null, signer.renew(bearer));
    }

    ApiResult write(OkHttpClient http, String bearer, String rpc, String body)
    {
        try
        {
            return post(http, "write/" + rpc, bearer, RequestBody.create(JSON, body), null, signer.write(bearer, rpc, body));
        }
        catch (GeneralSecurityException | IOException | RuntimeException ignored)
        {
            return new ApiResult(0, null, null);
        }
    }

    ApiResult screenshot(OkHttpClient http, String bearer, String events, byte[] png)
    {
        try
        {
            return post(http, "screenshot", bearer, RequestBody.create(PNG, png), events, signer.screenshot(bearer, events, png));
        }
        catch (GeneralSecurityException | IOException | RuntimeException ignored)
        {
            return new ApiResult(0, null, null);
        }
    }

    private ApiResult post(OkHttpClient http, String path, String bearer, RequestBody body, String events,
                           ProofSigner.Proof proof) throws IOException
    {
        String base = path.equals("write/fb_submit_progress")
            ? Supabase.PROJECT_URL + "/functions/v1/fb-progress/" : BASE;
        Request.Builder request = new Request.Builder().url(base + path)
            .header("Cache-Control", "no-store")
            .header("x-fb-key", proof.publicKey)
            .header("x-fb-time", Long.toString(proof.atMs))
            .header("x-fb-nonce", proof.nonce)
            .header("x-fb-signature", proof.signature)
            .post(body);
        if (events != null) request.header("x-fb-events", events);
        if (bearer != null) request.header("Authorization", "Bearer " + bearer);
        Call call = http.newCall(request.build());
        pending.add(call);
        try
        {
            if (closed || bearer != token || (bearer != null && System.currentTimeMillis() >= expiresMs))
                return new ApiResult(0, null, null);
            try (Response response = call.execute())
            {
                int code = response.code();
                if (code == 401) refusedAt = response.headers().getDate("Date");
                if (code != 200 && code != 409 && code != 404 && code != 422) return new ApiResult(code, null, null);
                if (response.body() == null) return new ApiResult(code, null, null);
                byte[] bytes = response.body().byteStream().readNBytes(1025);
                if (bytes.length > 1024) return new ApiResult(code, null, "Oversized reply");
                return new ApiResult(code, receipt(new String(bytes, StandardCharsets.UTF_8)), null);
            }
        }
        finally { pending.remove(call); }
    }

    // Both grant and write receipts are flat. Reject duplicate keys and ambiguous acknowledgements.
    private static JsonObject receipt(String json) throws IOException
    {
        JsonReader reader = new JsonReader(new StringReader(json));
        JsonObject fields = new JsonObject();
        reader.beginObject();
        while (reader.hasNext())
        {
            String name = reader.nextName();
            if (fields.has(name)) return null;
            if (reader.peek() == JsonToken.STRING) fields.addProperty(name, reader.nextString());
            else if (reader.peek() == JsonToken.NUMBER) fields.addProperty(name, Long.parseLong(reader.nextString()));
            else return null;
        }
        reader.endObject();
        return reader.peek() == JsonToken.END_DOCUMENT ? fields : null;
    }
}
