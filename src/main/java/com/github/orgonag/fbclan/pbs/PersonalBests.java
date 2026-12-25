package com.github.orgonag.fbclan.pbs;

import com.github.orgonag.fbclan.FinalBossConfig;
import com.github.orgonag.fbclan.core.ApiResult;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Session;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.config.ConfigManager;

/**
 * Keeps the clan PB board in step with the PBs RuneLite's Chat Commands
 * plugin already records per account (the source of truth, raid team
 * sizes included); the clan database is only a copy of it for display.
 * The first sync of each login sends every PB, so that copy always
 * matches this client whatever happened in between (a rename, another
 * backend, a reset); every 30 minutes after that, only what changed.
 * A PB that is new since the last successful sync is sent as "live"
 * (the clan-bests list shows those); everything else as "seed".
 */
@Slf4j
@Singleton
public class PersonalBests
{
    private static final int MAX_BATCH = 250; // fb_submit_pbs rejects > 300
    private static final Pattern INVALID_KEY = Pattern.compile("[\\p{Cc}<>]");
    // What was last synced, per RuneLite profile (kept outside the
    // plugin's settings group).
    private static final String GROUP = "finalbossui";
    private static final String KEY = "pbSynced";
    private static final Type TIMES = new TypeToken<Map<String, Double>>() {}.getType();

    private final FinalBossConfig config;
    private final Clan clan;
    private final ConfigManager configManager;
    private final ScheduledExecutorService executor;
    private final Gson gson;
    private Future<?> syncing; // Client thread only.
    private long syncingLogin;
    // The login (session generation) whose PBs have all been sent.
    private volatile long fullSync = -1;

    @Inject
    public PersonalBests(FinalBossConfig config, Clan clan, ConfigManager configManager,
                         @Named("finalboss") ScheduledExecutorService executor, Gson gson)
    {
        this.config = config;
        this.clan = clan;
        this.configManager = configManager;
        this.executor = executor;
        this.gson = gson;
    }

    // Client thread (the world-type check reads the client).
    public void sync()
    {
        Session session = clan.snapshot();
        if (!clan.current(session) || !config.enablePbUpload() || !clan.onStandardWorld()) return;
        if (syncing != null && syncingLogin == session.getGeneration() && !syncing.isDone()) return;
        String profile = session.getProfile();
        if (!profile.equals(configManager.getRSProfileKey())) return;
        Map<String, Double> now = stored(profile);
        Map<String, Double> before = lastSynced(profile);
        boolean everything = fullSync != session.getGeneration();
        List<JsonObject> sending = new ArrayList<>();
        now.forEach((key, seconds) -> {
            boolean fresh = before == null || !seconds.equals(before.get(key));
            if (!fresh && !everything) return;
            JsonObject e = new JsonObject();
            e.addProperty("boss_key", key);
            e.addProperty("seconds", seconds);
            e.addProperty("source", fresh && before != null ? "live" : "seed");
            sending.add(e);
        });
        if (sending.isEmpty())
        {
            // Record the first empty sync so later PBs count as live.
            if (before == null) configManager.setConfiguration(GROUP, profile, KEY, gson.toJson(now));
            return;
        }
        syncing = executor.submit(() -> {
            if (!submit(session, sending)) return;
            String snapshot = gson.toJson(now);
            clan.ifCurrent(session, () -> {
                configManager.setConfiguration(GROUP, profile, KEY, snapshot);
                fullSync = session.getGeneration();
            });
        });
        syncingLogin = session.getGeneration();
    }

    // Every PB the Chat Commands plugin holds for the current profile.
    private Map<String, Double> stored(String profile)
    {
        Map<String, Double> out = new TreeMap<>();
        for (String key : configManager.getRSProfileConfigurationKeys("personalbest", profile, ""))
        {
            // Match fb_submit_pbs so one unsupported local entry cannot hold back an entire sync.
            if (key == null || INVALID_KEY.matcher(key).find()) continue;
            String boss = key.trim();
            if (boss.isEmpty() || boss.length() > 100) continue;
            try
            {
                Double seconds = configManager.getConfiguration("personalbest", profile, key, double.class);
                if (seconds != null && seconds >= 0.01 && seconds < 86400) out.merge(boss, seconds, Math::min);
            }
            catch (RuntimeException e)
            {
                log.debug("Ignoring invalid stored PB");
            }
        }
        return out;
    }

    // Null when this profile has never synced.
    private Map<String, Double> lastSynced(String profile)
    {
        String json = configManager.getConfiguration(GROUP, profile, KEY);
        if (json == null || json.isEmpty()) return null;
        try
        {
            return gson.fromJson(json, TIMES);
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    // Executor.
    private boolean submit(Session session, List<JsonObject> entries)
    {
        boolean complete = true;
        for (int start = 0; start < entries.size(); start += MAX_BATCH)
        {
            if (!clan.current(session) || !config.enablePbUpload()) return false;
            JsonArray batch = new JsonArray();
            entries.subList(start, Math.min(start + MAX_BATCH, entries.size())).forEach(batch::add);
            JsonObject payload = new JsonObject();
            payload.addProperty("p_rsn", session.getRsn());
            payload.add("p_entries", batch);
            ApiResult result = clan.write(session, "fb_submit_pbs", payload);
            if (!result.acknowledged()) return false;
            // A partial receipt doesn't identify which PBs failed. Finish later batches
            // but retain the previous snapshot so this batch can be retried.
            JsonObject receipt = result.object();
            if (!new JsonPrimitive(batch.size()).equals(receipt.get("accepted"))
                || !new JsonPrimitive(0).equals(receipt.get("rejected"))) complete = false;
        }
        return complete;
    }
}
