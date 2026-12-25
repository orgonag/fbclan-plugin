package com.github.orgonag.fbclan.core;

import com.google.gson.JsonObject;
import java.util.Collections;
import java.util.EnumSet;
import java.util.concurrent.*;
import java.util.function.BiFunction;
import javax.inject.Inject;
import javax.inject.Named;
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
    public enum Status { VERIFYING, MEMBER, NOT_MEMBER, ERROR, UPDATE }
    public interface Listener { void onStatus(Status status); }
    private static final EnumSet<WorldType> SPECIAL_WORLDS = EnumSet.of(
        WorldType.SEASONAL, WorldType.DEADMAN, WorldType.TOURNAMENT_WORLD, WorldType.BETA_WORLD,
        WorldType.QUEST_SPEEDRUNNING, WorldType.NOSAVE_MODE, WorldType.FRESH_START_WORLD, WorldType.PVP_ARENA);
    private static final long FIRST_RETRY_MS = 30_000L;
    private static final long LAST_RETRY_MS = 15 * 60_000L;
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
    private transient volatile Membership membership = new Membership();
    private volatile long expiresMs;
    private boolean checking;
    private volatile boolean refused; // The roster's last answer was no.
    private long retryMs = FIRST_RETRY_MS;

    @Inject
    public Clan(Client client, ClientThread clientThread, @Named("finalboss") ScheduledExecutorService executor,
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
        return enabled && captured != null && captured == session && captured.isVerified()
            && System.currentTimeMillis() < expiresMs;
    }
    /** A known character the roster hasn't refused. Its drops wait on this computer until sign-in works. */
    public boolean mayLog(Session captured)
    {
        return enabled && !refused && captured == session && captured.getRsn() != null;
    }
    /** Now, on the server's clock once a refused sign-in has shown this computer's to be wrong. */
    public long now() { return System.currentTimeMillis() + membership.skewMs(); }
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
        if (captured == session && !checking && bearer == membership.token) check(captured);
    }

    public String rsn() { return session.getRsn(); }
    public boolean isVerified() { return current(session); }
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
        refused = false;
        retryMs = FIRST_RETRY_MS;
    }
    public synchronized void verifyAfter(long delaySeconds)
    {
        Session captured = session;
        if (delayed != null) delayed.cancel(false);
        delayed = executor.schedule(() -> clientThread.invokeLater(() -> verifyLogin(captured, false)), delaySeconds, TimeUnit.SECONDS);
    }
    /** Someone pressed Retry, so the waiting starts over from the shortest delay. */
    public synchronized void verify()
    {
        retryMs = FIRST_RETRY_MS;
        retry();
    }
    private void retry()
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
            if (retry) retryLater();
            else verifyAfter(1);
            return;
        }
        if (session.getRsn() != null)
        {
            // A region load can fire LOGGED_IN again. Only Retry and its timer repeat a failed check.
            if (Names.same(session.getRsn(), name) && profile.equals(session.getProfile()))
            {
                if (retry) verify(captured);
                else renew(captured); // A verified session only gets here once its time is up.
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
        if (enabled && captured == session && captured.isVerified() && !checking) check(captured);
    }

    private void check(Session captured)
    {
        checking = true;
        if (renewal != null) renewal.cancel(false); // The answer decides what comes next.
        Membership login = membership;
        executor.submit(() -> {
            Status result = login.check(http, captured.getRsn());
            clientThread.invokeLater(() -> complete(captured, result));
        });
    }

    private synchronized void complete(Session captured, Status result)
    {
        if (!enabled || captured != session) return;
        checking = false;
        if (result == Status.MEMBER || result == Status.NOT_MEMBER) refused = result == Status.NOT_MEMBER;
        long now = System.currentTimeMillis();
        if (result == Status.MEMBER && membership.expiresMs > now)
        {
            expiresMs = membership.expiresMs;
            retryMs = FIRST_RETRY_MS;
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
        // Both answers are final. Asking again can't change them.
        boolean answered = result == Status.NOT_MEMBER || result == Status.UPDATE;
        if (!answered) retryLater();
        listener.onStatus(answered ? result : Status.ERROR);
    }

    // Nothing is sent while locked, so an outage must not wait for someone to press Retry.
    private void retryLater()
    {
        schedule(this::retry, retryMs);
        retryMs = Math.min(retryMs * 2, LAST_RETRY_MS);
    }

    private void scheduleRenewal(Session captured, long delayMs)
    {
        schedule(() -> clientThread.invokeLater(() -> renew(captured)), delayMs);
    }

    private void schedule(Runnable next, long delayMs)
    {
        if (renewal != null) renewal.cancel(false);
        renewal = executor.schedule(next, delayMs, TimeUnit.MILLISECONDS);
    }

    public boolean onStandardWorld()
    {
        return Collections.disjoint(client.getWorldType(), SPECIAL_WORLDS);
    }
}
