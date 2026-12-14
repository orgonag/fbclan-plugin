package com.github.orgonag.fbclan.progress;

import com.github.orgonag.fbclan.FinalBossConfig;
import com.github.orgonag.fbclan.core.ApiResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

/** One profile's changed observations, plus at most one immutable unconfirmed batch. */
final class ProgressJournal
{
    private static final ZoneId CLAN_TIME = ZoneId.of("America/Regina");
    private static final int MAX_FILE = 4 * 1024 * 1024;
    private final Path path;
    private int estimatedBytes;
    private final JsonObject state;
    private boolean dirty;

    ProgressJournal(Path directory, String profile) throws IOException
    {
        String key = key(profile);
        path = directory.resolve(key + ".json");
        if (Files.exists(path))
        {
            long length = Files.size(path);
            if (length > MAX_FILE) throw new IOException("Oversized progress journal");
            estimatedBytes = (int) length;
            state = new JsonParser().parse(Files.readString(path)).getAsJsonObject();
            if (!key.equals(state.get("profile").getAsString()) || state.get("version").getAsInt() != 1
                || !state.get("seen").isJsonObject()) throw new IOException("Unrecognized progress journal");
            for (JsonElement event : state.getAsJsonArray("pending"))
                if (!ProgressValidation.event(event.getAsJsonObject())) throw new IOException("Invalid event");
            for (JsonElement batch : state.getAsJsonArray("held"))
                if (!ProgressValidation.batch(batch.getAsJsonObject())) throw new IOException("Invalid held batch");
            if (state.has("flight") && !ProgressValidation.batch(state.getAsJsonObject("flight")))
                throw new IOException("Invalid batch");
        }
        else
        {
            state = new JsonObject();
            state.addProperty("version", 1);
            state.addProperty("profile", key);
            state.add("pending", new JsonArray());
            state.add("seen", new JsonObject());
            state.add("held", new JsonArray());
        }
    }

    static String key(String profile)
    {
        return UUID.nameUUIDFromBytes(profile.getBytes(StandardCharsets.UTF_8)).toString();
    }

    boolean hasWork()
    {
        return state.has("flight") || state.getAsJsonArray("pending").size() > 0
            || state.getAsJsonArray("held").size() > 0;
    }

    long nextCheck(long now)
    {
        if (state.has("flight") || state.getAsJsonArray("held").size() > 0) return now;
        return state.has("since") ? state.get("since").getAsLong() + 3_600_000L : Long.MAX_VALUE;
    }

    private static long day(JsonObject event)
    {
        return Instant.ofEpochMilli(event.get("at").getAsLong()).atZone(CLAN_TIME).toLocalDate().toEpochDay();
    }

    // Reconnects and world hops often replay identical absolute values.
    boolean add(JsonObject event)
    {
        if (!ProgressValidation.event(event)) throw new IllegalArgumentException("Invalid event");
        JsonArray pending = state.getAsJsonArray("pending");
        // Leave room for the deduplication keys, batch envelopes and receipt bookkeeping.
        int cost = event.toString().getBytes(StandardCharsets.UTF_8).length + 1024;
        if (pending.size() >= 8192 || estimatedBytes + cost > MAX_FILE - 4096) return false;
        JsonObject seen = state.getAsJsonObject("seen");
        String type = event.get("type").getAsString();
        if ("xp".equals(type))
        {
            JsonObject values = new JsonObject();
            for (Map.Entry<String, JsonElement> entry : event.getAsJsonObject("values").entrySet())
            {
                String key = "xp/" + entry.getKey();
                if (!entry.getValue().equals(seen.get(key)))
                {
                    values.add(entry.getKey(), entry.getValue());
                    seen.add(key, entry.getValue());
                }
            }
            if (values.size() == 0) return true;
            event.add("values", values);
        }
        else if ("kc".equals(type) || "ca".equals(type) || "pb".equals(type))
        {
            String key = type + (event.has("boss") ? "/" + event.get("boss").getAsString() : "");
            JsonElement value = event.get("kc".equals(type) ? "count" : "pb".equals(type) ? "ms" : "points");
            if (value.equals(seen.get(key))) return true;
            seen.add(key, value);
        }
        estimatedBytes += cost;
        dirty = true;
        if (!state.has("since")) state.add("since", event.get("at"));
        if ("xp".equals(type) || "kc".equals(type))
        {
            // Keep the last observation per day and activity, plus all individual milestones and loot.
            for (int i = pending.size() - 1; i >= 0; i--)
            {
                JsonObject prior = pending.get(i).getAsJsonObject();
                if (!prior.get("type").equals(event.get("type")) || day(prior) != day(event)) continue;
                if ("kc".equals(type) && !prior.get("boss").equals(event.get("boss"))) continue;
                if ("xp".equals(type))
                {
                    JsonObject values = prior.getAsJsonObject("values");
                    event.getAsJsonObject("values").entrySet().forEach(e -> values.add(e.getKey(), e.getValue()));
                    event.add("values", values);
                }
                pending.set(i, event);
                return true;
            }
        }
        pending.add(event);
        return true;
    }

    JsonObject prepare(long now, boolean login, FinalBossConfig config) throws IOException
    {
        if (!config.uploadProgress()) return null;
        // A timed-out batch may already be stored. Never change its contents or UUID.
        JsonArray held = state.getAsJsonArray("held");
        if (state.has("flight") && !allowed(state.getAsJsonObject("flight"), config))
        {
            held.add(state.remove("flight"));
            dirty = true;
        }
        for (int i = 0; !state.has("flight") && i < held.size(); i++)
        {
            if (!allowed(held.get(i).getAsJsonObject(), config)) continue;
            state.add("flight", held.remove(i));
            dirty = true;
        }
        JsonArray pending = state.getAsJsonArray("pending");
        if (!state.has("flight") && pending.size() > 0 && (login || now - state.get("since").getAsLong() >= 3_600_000L))
        {
            JsonArray sending = new JsonArray();
            JsonArray rest = new JsonArray();
            int bytes = 128;
            for (JsonElement event : pending)
            {
                if (enabled(event, config) && sending.size() < 256 && bytes <= 65_536
                    && (bytes += event.toString().getBytes(StandardCharsets.UTF_8).length + 1) <= 65_536)
                    sending.add(event);
                else rest.add(event);
            }
            if (sending.size() > 0)
            {
                JsonObject batch = new JsonObject();
                batch.addProperty("version", 1);
                batch.addProperty("id", UUID.randomUUID().toString());
                batch.add("events", sending);
                state.add("flight", batch);
                state.add("pending", rest);
                if (rest.size() == 0) state.remove("since");
                // A paused category must not force the next hour's XP to upload on every check.
                else
                {
                    long since = now;
                    for (JsonElement event : rest)
                        if (enabled(event, config)) since = Math.min(since, event.getAsJsonObject().get("at").getAsLong());
                    state.addProperty("since", since);
                }
                dirty = true;
            }
        }
        save();
        return state.getAsJsonObject("flight");
    }

    static boolean allowed(JsonObject batch, FinalBossConfig config)
    {
        if (!config.uploadProgress()) return false;
        for (JsonElement event : batch.getAsJsonArray("events"))
            if (!enabled(event, config)) return false;
        return true;
    }

    private static boolean enabled(JsonElement event, FinalBossConfig config)
    {
        switch (event.getAsJsonObject().get("type").getAsString())
        {
            case "loot": return config.enableDropLogging();
            case "pb": return config.enablePbUpload();
            case "task": case "collection": case "ca": return config.enableStatsUpload();
            case "xp": case "kc": return true;
            default: return false;
        }
    }

    void reject() throws IOException
    {
        // Keep permanent rejections locally for diagnosis. Do not retry them or block new events.
        JsonObject batch = state.getAsJsonObject("flight");
        Path target = path.resolveSibling(path.getFileName() + "." + batch.get("id").getAsString() + ".rejected");
        write(target, batch.toString().getBytes(StandardCharsets.UTF_8));
        state.remove("flight");
        dirty = true;
        save();
    }

    boolean confirm(ApiResult result) throws IOException
    {
        if (!state.has("flight") || !result.acknowledged() || result.getHttpStatus() != 200
            || result.object().size() != 2 || !state.getAsJsonObject("flight").get("id").equals(result.object().get("id")))
            return false;
        JsonObject confirmed = state.remove("flight").getAsJsonObject();
        state.addProperty("lastConfirmedAt", System.currentTimeMillis());
        state.addProperty("lastConfirmedEvents", confirmed.getAsJsonArray("events").size());
        dirty = true;
        save();
        return true;
    }

    void save() throws IOException
    {
        if (!dirty) return;
        byte[] bytes = state.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE) throw new IOException("Progress journal full");
        write(path, bytes);
        estimatedBytes = bytes.length;
        dirty = false;
    }

    private static void write(Path path, byte[] bytes) throws IOException
    {
        Files.createDirectories(path.getParent());
        Path temp = Files.createTempFile(path.getParent(), "batch-", ".tmp");
        try
        {
            Files.write(temp, bytes);
            try { Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING); }
        }
        finally { Files.deleteIfExists(temp); }
    }
}
