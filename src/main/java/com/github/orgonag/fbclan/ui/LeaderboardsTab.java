package com.github.orgonag.fbclan.ui;

import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.pbs.Leaderboards.Entry;
import com.github.orgonag.fbclan.pbs.Leaderboards;
import com.github.orgonag.fbclan.pbs.PbFormat;
import com.github.orgonag.fbclan.stats.Dashboard.Named;
import com.github.orgonag.fbclan.stats.Dashboard;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.DoubleFunction;
import javax.inject.Inject;
import javax.inject.Singleton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import net.runelite.client.ui.FontManager;

/**
 * The clan dashboard as six highlight cards (weekly XP and EHB from Wise
 * Old Man, collection log, combat achievements, clan bests, GP this
 * week): top three and your own rank. A card opens the full board in
 * {@link BoardWindow}.
 */
@Singleton
public class LeaderboardsTab extends Tab
{
    static final String[] TITLES = {
        "XP Gained This Week", "EHB This Week", "Collection Log", "Combat Achievements", "Clan Bests", "GP This Week",
    };
    static final String[] SHORT = {"XP week", "EHB week", "Col log", "Combat ach.", "PBs", "GP week"};
    static final Color[] PLACE = {new Color(0xFFD700), new Color(0xC8C8C8), new Color(0xCD7F32)};
    private static final String NO_WEEK = "No data this week.";

    /** One ranked line. `tier` is the CA tier, else null. */
    static final class Row
    {
        final int rank;
        final String rsn;
        final String name;
        final String value;
        final String tier;

        Row(int rank, String rsn, String name, String value, String tier)
        {
            this.rank = rank;
            this.rsn = rsn;
            this.name = name;
            this.value = value;
            this.tier = tier;
        }
    }

    /** A whole board: its rows, the line shown when there are none, and a source caption. */
    static final class Board
    {
        final List<Row> rows;
        final String empty;
        final String caption;
        final String age;

        Board(List<Row> rows, String empty, String caption)
        {
            this(rows, empty, caption, "");
        }

        Board(List<Row> rows, String empty, String caption, String age)
        {
            this.rows = rows;
            this.empty = empty;
            this.age = age;
            this.caption = age.isEmpty() ? caption : caption + " · synced " + age;
        }
    }

    private final Leaderboards pbs;
    private final Dashboard dashboard;
    private final Clan clan;
    private final BoardWindow window;
    private static final long FRESH_MS = 15 * 60_000L;
    private static final long RETRY_MS = 30_000L;
    private long refreshAfter; // EDT only.

    @Inject
    public LeaderboardsTab(Leaderboards pbs, Dashboard dashboard, Clan clan,
                           @javax.inject.Named("finalboss") ScheduledExecutorService executor)
    {
        super("Leaderboards", executor);
        this.pbs = pbs;
        this.dashboard = dashboard;
        this.clan = clan;
        this.window = new BoardWindow(this);
        render();
    }

    @Override
    public void refresh()
    {
        if (System.currentTimeMillis() < refreshAfter)
        {
            render();
            return;
        }
        // Always try both sources. A partial failure should not replay every query on each click.
        load(() -> pbs.refresh() & dashboard.refresh(), ok -> {
            refreshAfter = System.currentTimeMillis() + (ok ? FRESH_MS : RETRY_MS);
            render();
            if (!ok) showError(Theme.REFRESH_FAILED);
        });
    }

    void closeWindow()
    {
        window.close();
    }

    private void render()
    {
        fill(() -> {
            for (int i = 0; i < TITLES.length; i++)
            {
                list.add(card(i));
            }
        });
        window.refresh();
    }

    // Title, #1 large, #2 and #3 small, then your rank (or the clan total for GP).
    private JPanel card(int index)
    {
        Board b = board(index, null);
        Card card = Theme.card(null);
        card.add(Theme.row(null, Theme.caps(TITLES[index]), Theme.text(b.age.isEmpty() ? "»" : b.age + "  »", Theme.SUB)));
        if (b.rows.isEmpty())
        {
            card.add(Theme.text(b.empty, Theme.SUB));
        }
        else
        {
            Row first = b.rows.get(0);
            JLabel name = Theme.bold(first.name, Theme.TEXT);
            name.setFont(FontManager.getRunescapeBoldFont());
            JLabel value = Theme.bold(first.value, Theme.GOLD);
            value.setFont(FontManager.getRunescapeBoldFont());
            // Clan bests are newest-first, not a ranking: no place numbers there.
            boolean ranked = index != 4;
            card.add(Theme.row(place(ranked, first.rank), name, value));
            JPanel runners = Theme.stack(1);
            for (int i = 1; i < Math.min(3, b.rows.size()); i++)
            {
                Row r = b.rows.get(i);
                runners.add(Theme.row(place(ranked, r.rank),
                    Theme.text(r.name, Theme.SOFT), Theme.text(r.value, Theme.GOLD)));
            }
            card.add(runners);
        }
        String foot = footer(index, b);
        if (foot != null) card.add(Theme.text(foot, Theme.ACCENT_HI));
        card.setToolTipText("Open the full " + TITLES[index] + " board");
        return Theme.onClick(card, () -> window.open(index, card));
    }

    // "You: #24 · 4.7M", the clan GP total, or the newest best's age.
    private String footer(int index, Board b)
    {
        if (index == 5)
        {
            Dashboard.GpWeek gp = dashboard.gpWeek();
            return gp == null ? null : "Clan: " + Dashboard.shortNumber(gp.getTotalGp()) + " GP · " + gp.getDropCount() + " drops";
        }
        if (index == 4)
        {
            List<Entry> recent = pbs.recent();
            return recent == null || recent.isEmpty() ? null : "Newest " + Theme.timeAgo(recent.get(0).getAchievedAt());
        }
        Row mine = mine(b);
        return mine == null ? null : "You: #" + mine.rank + " · " + mine.value;
    }

    Row mine(Board b)
    {
        String me = Names.player(clan.rsn());
        for (Row r : b.rows)
        {
            if (!me.isEmpty() && me.equals(Names.player(r.rsn))) return r;
        }
        return null;
    }

    // ------------------------------------------------------------ data

    // `boss` only matters for clan bests: null = the newest bests across bosses.
    Board board(int index, String boss)
    {
        switch (index)
        {
            case 0:
                return wom(Dashboard.XP, v -> Dashboard.shortNumber((long) v), "via Wise Old Man", NO_WEEK);
            case 1:
                return wom(Dashboard.EHB, Dashboard::oneDecimal, "efficient hours bossed", NO_WEEK);
            case 2:
                return wom(Dashboard.COLLECTIONS, v -> String.format("%,d", (long) v), "from the OSRS hiscores via Wise Old Man",
                    "Waiting for the Wise Old Man sync.");
            case 3:
            {
                if (dashboard.caBoard() == null) return unloaded("uploaded by members' clients");
                List<Row> rows = new ArrayList<>();
                Ranker rank = new Ranker();
                for (Dashboard.CaEntry e : dashboard.caBoard())
                {
                    rows.add(new Row(rank.of(e.getPoints()), e.getRsn(), e.getRsn(), String.format("%,d", e.getPoints()), e.getTier()));
                }
                return new Board(rows, "No combat achievements uploaded yet.", "uploaded by members' clients");
            }
            case 4:
            {
                if (boss == null && pbs.recent() == null) return unloaded("newest first");
                List<Row> rows = new ArrayList<>();
                if (boss == null)
                {
                    for (Entry e : pbs.recent())
                    {
                        rows.add(new Row(0, e.getRsn(), PbFormat.boss(e.getBossKey()) + " · " + e.getRsn(),
                            PbFormat.seconds(e.getSeconds()), null));
                    }
                    return new Board(rows, "No new clan bests yet.", "newest first");
                }
                Ranker rank = new Ranker();
                for (Entry e : pbs.board())
                {
                    if (e.getBossKey().equals(boss))
                    {
                        rows.add(new Row(rank.of(e.getSeconds()), e.getRsn(), e.getRsn(), PbFormat.seconds(e.getSeconds()), null));
                    }
                }
                return new Board(rows, "No personal bests recorded yet.", "all-time");
            }
            default:
            {
                if (dashboard.gpWeek() == null) return unloaded("logged drops");
                return new Board(named(dashboard.gpWeek().getTop(), v -> Dashboard.shortNumber((long) v)),
                    "No logged drops in the last 7 days.", "logged drops (1M+/notables) · last 7 days");
            }
        }
    }

    // All-time PB bosses, display name -> key, sorted by name.
    Map<String, String> bosses()
    {
        Map<String, String> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Entry e : pbs.board())
        {
            out.put(PbFormat.boss(e.getBossKey()), e.getBossKey());
        }
        return out;
    }

    private Board wom(String metric, DoubleFunction<String> fmt, String caption, String empty)
    {
        Dashboard.Feed feed = dashboard.feed(metric);
        if (feed == null) return unloaded(caption);
        return new Board(named(feed.getEntries(), fmt), empty, caption, Theme.timeAgo(feed.getUpdatedAt()));
    }

    private static Board unloaded(String caption)
    {
        return new Board(Collections.emptyList(), "Not loaded yet.", caption);
    }

    private static List<Row> named(List<Named> entries, DoubleFunction<String> fmt)
    {
        List<Row> rows = new ArrayList<>();
        Ranker rank = new Ranker();
        for (Named e : entries)
        {
            rows.add(new Row(rank.of(e.getValue()), e.getRsn(), e.getRsn(), fmt.apply(e.getValue()), null));
        }
        return rows;
    }

    // Gold, silver, bronze for places 1-3; grey after.
    static Color placeColor(int rank)
    {
        return rank >= 1 && rank <= 3 ? PLACE[rank - 1] : Theme.FAINT;
    }

    // A card's place label; clan bests are newest-first, not ranked, so they get a dot.
    private static JLabel place(boolean ranked, int rank)
    {
        return ranked ? Theme.bold(Integer.toString(rank), placeColor(rank)) : Theme.bold("·", Theme.FAINT);
    }

    // Dense ranking: equal values share a place and the next value takes the
    // next place (1, 1, 1, 2, 2, ...). Rows arrive best first.
    private static final class Ranker
    {
        private Object last;
        private int rank;

        int of(Object value)
        {
            if (rank == 0 || !value.equals(last))
            {
                rank++;
                last = value;
            }
            return rank;
        }
    }

    // GM cyan, Master red, Elite gold, others grey.
    static JLabel tierBadge(String tier)
    {
        switch (tier)
        {
            case "Grandmaster": return Theme.bold("GM", new Color(0x7DF9FF));
            case "Master": return Theme.bold("MASTER", new Color(0xFF6B6B));
            case "Elite": return Theme.bold("ELITE", Theme.GOLD);
            default: return Theme.bold(tier.toUpperCase(Locale.ROOT), Theme.FAINT);
        }
    }
}
