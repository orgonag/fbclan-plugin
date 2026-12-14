package com.github.orgonag.fbclan.core;

import com.google.gson.JsonObject;
import java.util.Collections;
import java.util.EnumSet;
import java.util.concurrent.*;
import java.util.function.BiFunction;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.*;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import okhttp3.Authenticator;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;

/** Session generations prevent old asynchronous verification from authorizing a new login. */
@Singleton
public class Clan
{
    public enum Status { VERIFYING, MEMBER, NOT_MEMBER, ERROR }
    public interface Listener { void onStatus(Status status); }
    private static final EnumSet<WorldType> SPECIAL_WORLDS = EnumSet.of(
        WorldType.SEASONAL, WorldType.DEADMAN, WorldType.TOURNAMENT_WORLD, WorldType.BETA_WORLD,
        WorldType.QUEST_SPEEDRUNNING, WorldType.NOSAVE_MODE, WorldType.FRESH_START_WORLD, WorldType.PVP_ARENA);
    private final Client client;
    private final ClientThread clientThread;
    private final ScheduledExecutorService executor;
    private final OkHttpClient http;
    private final ConfigManager configManager;
    private volatile Session session = new Session(0, null, null, false);
    private volatile boolean enabled;
    private volatile Listener listener = s -> {};
    private Future<?> delayed;
    private Future<?> renewal;
    private transient Membership membership = new Membership();
    private volatile long expiresMs;
    private boolean checking;

    @Inject
    public Clan(Client client, ClientThread clientThread, ScheduledExecutorService executor,
                OkHttpClient http, ConfigManager configManager)
    {
        this.client = client;
        this.clientThread = clientThread;
        this.executor = executor;
        this.http = http.newBuilder().callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .authenticator(Authenticator.NONE).cookieJar(CookieJar.NO_COOKIES).cache(null).build();
        this.configManager = configManager;
    }
    public void setListener(Listener listener) { this.listener = listener; }
    public Session snapshot() { return session; }
    public boolean current(Session captured) {
        return enabled && captured != null && captured == session && captured.canUpload()
            && System.currentTimeMillis() < expiresMs;
    }
    // Commit a local sync marker without racing a login change. Never do network I/O here.
    public synchronized void ifCurrent(Session captured, Runnable update)
    {
        if (current(captured)) update.run();
    }

    public ApiResult write(Session captured, String rpc, JsonObject args)
    {
        return submit(captured, (login, bearer) -> login.write(http, bearer, rpc, args.toString()),
            !"fb_submit_progress".equals(rpc));
    }

    public ApiResult screenshot(Session captured, String events, byte[] png)
    {
        return submit(captured, (login, bearer) -> login.screenshot(http, bearer, events, png), true);
    }

    /** Worker only. Capture one login and token together, then sign without holding the client lock. */
    private ApiResult submit(Session captured, BiFunction<Membership, String, ApiResult> send, boolean affectsPanel)
    {
        Membership login;
        String bearer;
        synchronized (this)
        {
            if (!current(captured)) return new ApiResult(401, null, null);
            login = membership;
            bearer = login.token;
        }
        ApiResult result = send.apply(login, bearer);
        // A failure of the optional history endpoint must never lock the existing panel.
        if (affectsPanel && result.getHttpStatus() == 401) clientThread.invokeLater(() -> rejected(captured, bearer));
        return result;
    }

    private synchronized void rejected(Session captured, String bearer)
    {
        // A previous request can finish after a successful renewal. Never invalidate its replacement.
        if (captured != session || checking || bearer != membership.token) return;
        if (renewal != null) renewal.cancel(false);
        complete(captured, Status.ERROR);
    }

    public String rsn() { return session.getRsn(); }
    public boolean isVerified() { return current(session); }
    public boolean canUpload() { return current(session); }
    public synchronized void activate() { enabled = true; reset(); }
    public synchronized void deactivate() { enabled = false; reset(); listener = s -> {}; }
    public synchronized void reset()
    {
        session = new Session(session.getGeneration() + 1, null, null, false);
        if (delayed != null) delayed.cancel(false);
        if (renewal != null) renewal.cancel(false);
        membership.close();
        membership = new Membership();
        expiresMs = 0;
        checking = false;
    }
    public synchronized void verifyAfter(long delaySeconds)
    {
        Session captured = session;
        if (delayed != null) delayed.cancel(false);
        delayed = executor.schedule(() -> clientThread.invokeLater(() -> verifyLogin(captured, false)), delaySeconds, TimeUnit.SECONDS);
    }
    public void verify()
    {
        Session captured = session;
        clientThread.invokeLater(() -> verifyLogin(captured, true));
    }
    private synchronized void verifyLogin(Session captured, boolean retry)
    {
        if (!enabled || captured != session) return;
        if (retry && (checking || captured.isVerified() || captured.getRsn() == null)) return;
        GameState state = client.getGameState();
        if (state == GameState.LOGIN_SCREEN) return;
        Player player = state == GameState.LOGGED_IN ? client.getLocalPlayer() : null;
        String name = player == null ? null : player.getName();
        String profile = Names.normalize(name).isEmpty() ? null : configManager.getRSProfileKey();
        if (profile == null)
        {
            if (!retry) verifyAfter(1);
            return;
        }
        if (session.getRsn() != null)
        {
            // A region load can fire LOGGED_IN again. Only Retry repeats a failed check.
            if (Names.same(session.getRsn(), name) && profile.equals(session.getProfile()))
            {
                if (retry) verify(captured);
                return;
            }
            reset();
        }
        session = new Session(session.getGeneration(), name, profile, false);
        verify(session);
    }
    private synchronized void verify(Session captured)
    {
        if (!enabled || captured != session || captured.getRsn() == null || captured.isVerified() || checking) return;
        listener.onStatus(Status.VERIFYING);
        check(captured);
    }

    private synchronized void renew(Session captured)
    {
        if (!enabled || captured != session || !captured.isVerified() || checking) return;
        if (renewal != null) renewal.cancel(false);
        if (System.currentTimeMillis() >= expiresMs) complete(captured, Status.ERROR);
        else check(captured);
    }

    private void check(Session captured)
    {
        checking = true;
        Membership login = membership;
        executor.submit(() -> {
            Status result = login.check(http, captured.getRsn(), captured.isVerified());
            clientThread.invokeLater(() -> complete(captured, result));
        });
    }

    private synchronized void complete(Session captured, Status result)
    {
        if (!enabled || captured != session) return;
        checking = false;
        long now = System.currentTimeMillis();
        if (result == Status.MEMBER && membership.expiresMs > now)
        {
            expiresMs = membership.expiresMs;
            // Keep the same snapshot on renewal so existing polls and uploads stay valid.
            if (!captured.isVerified())
                session = new Session(captured.getGeneration(), captured.getRsn(), captured.getProfile(), true);
            scheduleRenewal(session, expiresMs - now - Membership.RENEW_EARLY_MS);
            if (!captured.isVerified()) listener.onStatus(Status.MEMBER);
            return;
        }
        if (result == null && captured.isVerified() && now < expiresMs)
        {
            // Transient renewal failure. Never extend the last verified expiry locally.
            scheduleRenewal(captured, Math.min(60_000L, expiresMs - now));
            return;
        }
        membership.clearToken();
        expiresMs = 0;
        session = new Session(captured.getGeneration(), captured.getRsn(), captured.getProfile(), false);
        listener.onStatus(result == Status.NOT_MEMBER ? Status.NOT_MEMBER : Status.ERROR);
    }

    private void scheduleRenewal(Session captured, long delayMs)
    {
        renewal = executor.schedule(() -> clientThread.invokeLater(() -> renew(captured)), delayMs, TimeUnit.MILLISECONDS);
    }

    public boolean onStandardWorld()
    {
        return Collections.disjoint(client.getWorldType(), SPECIAL_WORLDS);
    }
}
