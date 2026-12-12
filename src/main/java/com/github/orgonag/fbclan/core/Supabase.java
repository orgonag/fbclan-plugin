package com.github.orgonag.fbclan.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * The clan database (Supabase / PostgREST). The public anon key identifies
 * the project. The server must enforce access to data and storage.
 *
 * Only public reads use this client. Run network calls on the executor.
 */
@Slf4j
@Singleton
public class Supabase
{
    public static final String PROJECT_URL = "https://rzhtoqadvbxylwjndnlo.supabase.co";
    private static final String ANON_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6InJ6aHRvcWFkdmJ4eWx3am5kbmxvIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzU2OTU5MDMsImV4cCI6MjA5MTI3MTkwM30.WzWJXS2cpvwnRVBQEroLTsu_iU0j_kkI1wSQhM8eJY0";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    private final OkHttpClient http;

    @Inject
    public Supabase(OkHttpClient http)
    {
        this.http = http.newBuilder().callTimeout(20, TimeUnit.SECONDS).followRedirects(false).build();
    }

    // ------------------------------------------------------------ reads

    // Rows matching a PostgREST query ("select=a,b&order=x.desc"). Null
    // on failure, so a cache can keep its previous value and still clear
    // when the table is genuinely empty.
    public JsonArray getOrNull(String table, String query)
    {
        JsonArray all = new JsonArray();
        boolean limited = query.contains("limit=");
        while (all.size() < 100_000)
        {
            Request.Builder builder = base(PROJECT_URL + "/rest/v1/" + table + "?" + query
                + (limited ? "" : "&offset=" + all.size() + "&limit=500"));
            if (!limited) builder.header("Prefer", "count=exact");
            ApiResult result = execute(builder.get().build());
            if (!result.delivered() || result.getBody() == null || !result.getBody().isJsonArray()) return null;
            JsonArray rows = result.getBody().getAsJsonArray();
            if (limited) return rows;
            all.addAll(rows);
            long total = result.totalRows();
            if (total >= 0 ? all.size() >= total : rows.size() < 500) return all;
            if (rows.size() == 0) return null; // Incomplete page. Keep the previous cache.
        }
        log.warn("Supabase result exceeds supported size for {}", table);
        return null;
    }

    public ApiResult board()
    {
        return execute(base(PROJECT_URL + "/rest/v1/rpc/fb_board").post(RequestBody.create(JSON, "{}")).build());
    }

    private ApiResult execute(Request request)
    {
        try (Response response = http.newCall(request).execute())
        {
            String raw = "";
            if (response.body() != null)
            {
                byte[] bytes = response.body().byteStream().readNBytes(8_000_001);
                if (bytes.length > 8_000_000) return new ApiResult(response.code(), null, "Response too large");
                raw = new String(bytes, StandardCharsets.UTF_8);
            }
            JsonElement body = raw.isEmpty() ? null : new JsonParser().parse(raw);
            return new ApiResult(response.code(), body, null, response.header("Content-Range"));
        }
        catch (IOException | RuntimeException e)
        {
            log.debug("Supabase request unavailable ({})", e.getClass().getSimpleName());
            return new ApiResult(0, null, "Cannot reach the clan database");
        }
    }

    public static String publicUrl(String bucket, String path)
    {
        return PROJECT_URL + "/storage/v1/object/public/" + bucket + "/" + path;
    }

    // ------------------------------------------------------------ helpers

    private static Request.Builder base(String url)
    {
        return new Request.Builder()
            .url(url)
            .header("apikey", ANON_KEY)
            .header("Authorization", "Bearer " + ANON_KEY);
    }

    // ------------------------------------------------------------ JSON

    public static String str(JsonObject row, String key)
    {
        JsonElement el = row.get(key);
        return el == null || !el.isJsonPrimitive() ? "" : el.getAsString().trim();
    }

    public static boolean has(JsonObject row, String key)
    {
        JsonElement el = row.get(key);
        return el != null && !el.isJsonNull();
    }

    public static int intOr(JsonObject row, String key, int def)
    {
        Integer value = intOrNull(row, key);
        return value == null ? def : value;
    }

    public static long longOr(JsonObject row, String key, long def)
    {
        try { return has(row, key) ? new BigDecimal(str(row, key)).longValueExact() : def; }
        catch (RuntimeException e) { return def; }
    }

    public static Integer intOrNull(JsonObject row, String key)
    {
        try { return has(row, key) ? new BigDecimal(str(row, key)).intValueExact() : null; }
        catch (RuntimeException e) { return null; }
    }

    public static double doubleOr(JsonObject row, String key, double def)
    {
        try { double value = Double.parseDouble(str(row, key)); return Double.isFinite(value) ? value : def; }
        catch (RuntimeException e) { return def; }
    }

    public static boolean bool(JsonObject row, String key)
    {
        return "true".equals(str(row, key));
    }

    public static Instant instant(JsonObject row, String key, Instant def)
    {
        try
        {
            return has(row, key) ? OffsetDateTime.parse(row.get(key).getAsString()).toInstant() : def;
        }
        catch (RuntimeException e)
        {
            return def;
        }
    }
}
