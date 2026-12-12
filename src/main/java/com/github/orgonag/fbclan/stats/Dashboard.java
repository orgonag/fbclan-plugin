package com.github.orgonag.fbclan.stats;

import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Supabase;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Value;

/**
 * Read side of the clan dashboard: the combat-achievement top 20 (member
 * uploads), GP this week (logged drops), and the Wise Old Man boards
 * served from the wom_cache table: weekly XP/EHB podiums and the
 * collection-log top 20 from the hiscores (a sync script fills it; the
 * plugin never calls WOM for this). Every source
 * fails soft independently, keeping last-known data.
 */
@Singleton
public class Dashboard
{
    @Value
    public static class Named
    {
        String rsn;
        double value;
    }

    public static final String XP = "gains_overall_week";
    public static final String EHB = "gains_ehb_week";
    public static final String COLLECTIONS = "collections_logged";

    @Value
    public static class Feed
    {
        List<Named> entries;
        String updatedAt;
    }

    @Value
    public static class CaEntry
    {
        String rsn;
        int points;
        String tier;
    }

    @Value
    public static class GpWeek
    {
        long totalGp;
        int dropCount;
        List<Named> top;
    }

    private final Supabase db;

    private volatile List<CaEntry> caBoard = Collections.emptyList();
    private volatile GpWeek gpWeek = new GpWeek(0, 0, Collections.emptyList());
    private volatile Map<String, Feed> feeds = Collections.emptyMap();

    @Inject
    public Dashboard(Supabase db)
    {
        this.db = db;
    }

    public Feed feed(String metric)
    {
        return feeds.get(metric);
    }

    public List<CaEntry> caBoard()
    {
        return caBoard;
    }

    public GpWeek gpWeek()
    {
        return gpWeek;
    }

    // Executor. Each source fails soft independently, keeping its
    // previous value; an empty result is real and clears it.
    public boolean refresh()
    {
        JsonArray ca = db.getOrNull("ca_leaderboard", "select=rsn,ca_points,tier&order=ca_points.desc,rsn.asc");
        if (ca != null)
        {
            List<CaEntry> out = new ArrayList<>();
            for (JsonElement el : ca)
            {
                if (!el.isJsonObject()) continue;
                JsonObject r = el.getAsJsonObject();
                String rsn = Supabase.str(r, "rsn");
                if (!rsn.isEmpty() && Supabase.has(r, "ca_points"))
                {
                    out.add(new CaEntry(rsn, Supabase.intOr(r, "ca_points", 0), Supabase.str(r, "tier")));
                }
            }
            caBoard = Collections.unmodifiableList(out);
        }
        JsonArray total = db.getOrNull("gp_week_total", "select=total_gp,drop_count&limit=1");
        if (total != null && total.size() > 0 && !total.get(0).isJsonObject()) total = null;
        JsonArray top = total == null ? null : db.getOrNull("gp_week_top", "select=rsn,gp&order=gp.desc,rsn.asc");
        if (top != null)
        {
            JsonObject t = total.size() > 0 ? total.get(0).getAsJsonObject() : new JsonObject();
            List<Named> names = new ArrayList<>();
            for (JsonElement el : top)
            {
                if (!el.isJsonObject()) continue;
                JsonObject r = el.getAsJsonObject();
                String rsn = Supabase.str(r, "rsn");
                if (!rsn.isEmpty() && Supabase.has(r, "gp")) names.add(new Named(rsn, Supabase.doubleOr(r, "gp", 0)));
            }
            gpWeek = new GpWeek(Supabase.longOr(t, "total_gp", 0), Supabase.intOr(t, "drop_count", 0),
                Collections.unmodifiableList(names));
        }
        JsonArray wom = db.getOrNull("wom_cache", "select=metric,payload,updated_at&metric=in.("
            + XP + "," + EHB + "," + COLLECTIONS + ")&limit=3");
        if (wom != null) applyWomCache(wom);
        return ca != null && top != null && wom != null;
    }

    // Publish each metric's results and timestamp together. WOM refreshes can fail independently.
    private void applyWomCache(JsonArray rows)
    {
        Map<String, Feed> next = new HashMap<>();
        for (JsonElement el : rows)
        {
            if (!el.isJsonObject()) continue;
            JsonObject row = el.getAsJsonObject();
            String metric = Supabase.str(row, "metric");
            boolean collections = COLLECTIONS.equals(metric);
            if (!collections && !XP.equals(metric) && !EHB.equals(metric)) continue;
            JsonElement payload = row.get("payload");
            if (payload == null || !payload.isJsonArray()) continue;
            List<Named> entries = parseWom(payload.getAsJsonArray(), collections ? "score" : "gained",
                collections ? 20 : Integer.MAX_VALUE);
            next.put(metric, new Feed(entries, Supabase.str(row, "updated_at")));
        }
        feeds = next;
    }

    // Reads only player.displayName and data.<field> ("gained" for the weekly
    // gains, "score" for hiscores), so a trimmed payload works too.
    private static List<Named> parseWom(JsonArray rows, String field, int max)
    {
        List<Named> out = new ArrayList<>();
        for (JsonElement el : rows)
        {
            if (out.size() >= max) break;
            if (!el.isJsonObject()) continue;
            JsonObject row = el.getAsJsonObject();
            if (!Supabase.has(row, "player") || !Supabase.has(row, "data") || !row.get("player").isJsonObject() || !row.get("data").isJsonObject())
            {
                continue;
            }
            JsonObject player = row.getAsJsonObject("player");
            JsonObject data = row.getAsJsonObject("data");
            String name = Names.untagged(Supabase.str(player, "displayName"));
            if (!name.isEmpty() && Supabase.has(data, field))
            {
                out.add(new Named(name, Supabase.doubleOr(data, field, 0)));
            }
        }
        return Collections.unmodifiableList(out);
    }

    // ------------------------------------------------------------ formatting

    // 9_800_000 -> "9.8M", 14_200_000 -> "14M".
    public static String shortNumber(long n)
    {
        if (n >= 1_000_000_000L)
        {
            return unit(n, 1_000_000_000L) + "B";
        }
        if (n >= 1_000_000L)
        {
            return unit(n, 1_000_000L) + "M";
        }
        if (n >= 1_000L)
        {
            return unit(n, 1_000L) + "K";
        }
        return Long.toString(n);
    }

    public static String oneDecimal(double d)
    {
        return String.format(Locale.ROOT, "%.1f", d);
    }

    private static String unit(long n, long divisor)
    {
        double d = (double) n / divisor;
        if (d >= 10)
        {
            return Long.toString(n / divisor);
        }
        String s = oneDecimal(d);
        return s.endsWith(".0") ? s.substring(0, s.length() - 2) : s;
    }
}
