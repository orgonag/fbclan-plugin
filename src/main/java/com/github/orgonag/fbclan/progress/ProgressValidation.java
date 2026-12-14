package com.github.orgonag.fbclan.progress;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Set;
import java.util.regex.Pattern;

/** Validate the complete v1 wire shape before trusting saved observations. */
final class ProgressValidation
{
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Pattern LABEL = Pattern.compile("[a-zA-Z0-9 '\"()\\[\\],.\\-:!/?&+%_]{1,120}");
    private static final Pattern UNSAFE = Pattern.compile("(?i)//|\\]\\(|__|\\b(?:https?|ftp|data|javascript|mailto):"
        + "|www\\.|[a-z0-9]\\.[a-z]{2,}\\b|\\d+\\.\\d+\\.\\d+\\.\\d+");
    private static final Set<String> SKILLS = Set.of(
        "ATTACK", "DEFENCE", "STRENGTH", "HITPOINTS", "RANGED", "PRAYER", "MAGIC", "COOKING", "WOODCUTTING",
        "FLETCHING", "FISHING", "FIREMAKING", "CRAFTING", "SMITHING", "MINING", "HERBLORE", "AGILITY", "THIEVING",
        "SLAYER", "FARMING", "RUNECRAFT", "HUNTER", "CONSTRUCTION", "SAILING");

    private ProgressValidation() {}

    static boolean label(String value)
    {
        return value != null && value.equals(value.trim()) && LABEL.matcher(value).matches()
            && value.chars().anyMatch(Character::isLetterOrDigit) && !UNSAFE.matcher(value).find();
    }

    private static String text(JsonElement value)
    {
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : "";
    }

    private static boolean integer(JsonElement value, long min, long max)
    {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return false;
        // The journal writes decimal integers. Gson's getAsLong can truncate or wrap invalid input.
        String raw = value.getAsString();
        if (raw.length() > 13) return false;
        try
        {
            long n = Long.parseLong(raw);
            return n >= min && n <= max && Long.toString(n).equals(raw);
        }
        catch (NumberFormatException e) { return false; }
    }

    static boolean event(JsonObject row)
    {
        if (row == null || !integer(row.get("at"), 1_577_836_800_000L, System.currentTimeMillis() + 300_000L))
            return false;
        // Each case checks the required keys and exact size, excluding any extra fields.
        switch (text(row.get("type")))
        {
            case "xp":
                JsonElement values = row.get("values");
                return row.size() == 3 && values != null && values.isJsonObject() && values.getAsJsonObject().size() > 0
                    && values.getAsJsonObject().entrySet().stream()
                        .allMatch(e -> SKILLS.contains(e.getKey()) && integer(e.getValue(), 0, 200_000_000));
            case "kc":
                return row.size() == 4 && label(text(row.get("boss"))) && integer(row.get("count"), 1, Integer.MAX_VALUE);
            case "pb":
                return row.size() == 4 && label(text(row.get("boss"))) && integer(row.get("ms"), 10, 86_399_999);
            case "ca":
                return row.size() == 3 && integer(row.get("points"), 1, 10_000);
            case "collection":
                return row.size() == 3 && label(text(row.get("item")));
            case "task":
                return row.size() == 3 && label(text(row.get("task")));
            case "loot":
                JsonElement items = row.get("items");
                if (row.size() != 4 || !label(text(row.get("source"))) || items == null || !items.isJsonArray())
                    return false;
                JsonArray lines = items.getAsJsonArray();
                if (lines.size() < 1 || lines.size() > 128) return false;
                for (JsonElement item : lines)
                {
                    if (!item.isJsonArray()) return false;
                    JsonArray line = item.getAsJsonArray();
                    if (line.size() != 3 || !integer(line.get(0), 1, Integer.MAX_VALUE)
                        || !integer(line.get(1), 1, Integer.MAX_VALUE) || !integer(line.get(2), 0, Integer.MAX_VALUE))
                        return false;
                }
                return true;
            default:
                return false;
        }
    }

    static boolean batch(JsonObject batch)
    {
        if (batch == null || batch.size() != 3 || !integer(batch.get("version"), 1, 1)
            || !ID.matcher(text(batch.get("id"))).matches() || !batch.has("events") || !batch.get("events").isJsonArray())
            return false;
        JsonArray events = batch.getAsJsonArray("events");
        if (events.size() < 1 || events.size() > 256) return false;
        for (JsonElement row : events)
            if (!row.isJsonObject() || !event(row.getAsJsonObject())) return false;
        // Every permitted key and value is ASCII, so this is also the signed UTF-8 byte count.
        return batch.toString().length() <= 65_536;
    }
}
