package com.github.orgonag.fbclan.ui;

import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.core.Supabase;
import com.github.orgonag.fbclan.drops.DropLogger;
import com.github.orgonag.fbclan.drops.DropRules;
import com.github.orgonag.fbclan.drops.PetCatalog;
import com.github.orgonag.fbclan.stats.Dashboard;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.Graphics;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.plugins.loottracker.LootTrackerPlugin;

/** Two 50-row feeds. The rolling day is clan-wide, independent of the selected feed or search. */
@Singleton
public class DropLogTab extends Tab
{
    private enum Filter
    {
        ALL("All"), MINE("Mine"), RARE("Rare+"), PETS("Pets");

        final String label;

        Filter(String label)
        {
            this.label = label;
        }
    }

    private final DropLogger drops;
    private final DropViewer viewer;
    private final DropIcons icons;
    private final Clan clan;
    private final PluginManager plugins;
    private final JTextField find = Theme.field("", 80);
    private final JTextArea feedback = Theme.wrap("", Theme.SOFT);
    private final JTextArea warning = Theme.wrap("Enable Loot Tracker for raid and chest drops.", Theme.ACCENT_HI);
    private Feed all = new Feed();
    private Feed mine = new Feed();
    private Page day;
    private long requested, newest;
    private Filter filter = Filter.ALL;
    private Session owner;

    @Inject
    DropLogTab(DropLogger drops, DropViewer viewer, DropIcons icons, Clan clan, @Named("finalboss") ScheduledExecutorService executor,
               PluginManager plugins)
    {
        super("Drop Log", executor);
        this.drops = drops;
        this.viewer = viewer;
        this.icons = icons;
        this.clan = clan;
        this.plugins = plugins;
        control(new Choice<>(Arrays.asList(Filter.values()), f -> f.label, filter, f -> {
            Feed before = feed();
            filter = f;
            if (feed() == before) render();
            else refresh();
        }));
        find.setToolTipText("Search the latest 50 by player, item or source");
        Theme.onEdit(find, this::render);
        control(Theme.row(Theme.text("Find", Theme.SUB), find, null));
        warning.setVisible(false);
        feedback.setVisible(false);
        control(warning);
        control(feedback);
        drops.status().onChange(() -> SwingUtilities.invokeLater(this::feedback));
    }

    private Feed feed() { return filter == Filter.MINE ? mine : all; }

    @Override
    public void refresh()
    {
        Session session = clan.snapshot();
        if (!clan.current(session)) return;
        if (session != owner)
        {
            clearFeeds();
            owner = session;
        }
        feedback();
        warning.setVisible(drops.logging() && plugins.getPlugins().stream()
            .noneMatch(p -> p instanceof LootTrackerPlugin && plugins.isPluginActive(p)));
        Feed target = feed();
        if (!target.loading && System.currentTimeMillis() >= target.retryAt)
        {
            boolean personal = target == mine;
            long request = ++requested;
            target.loading = true;
            target.error = null;
            Theme.async(executor, () -> new Page(drops.recent(session, personal)), page -> {
                if (session != owner || !clan.current(session)) return;
                target.rows = page.rows;
                icons.prepare(page.rows, () -> {
                    if (owner == session && feed() == target && target.rows == page.rows) render();
                });
                // Both feeds carry the same clan totals. A late reply must not roll them back.
                if (request > newest)
                {
                    newest = request;
                    day = page;
                }
                if (feed() == target || day == page) render();
            }, error -> {
                target.loading = false;
                if (session != owner || !clan.current(session)) return;
                target.retryAt = System.currentTimeMillis() + 30_000;
                target.error = error;
                if (error != null && feed() == target) render();
            });
        }
        render();
    }

    private void feedback()
    {
        String text = drops.status().text(drops.logging());
        feedback.setText(text);
        feedback.setVisible(!text.isEmpty());
    }

    public void closeViewer()
    {
        viewer.close();
        clearFeeds();
        render();
    }

    private void clearFeeds()
    {
        owner = null;
        day = null;
        all = new Feed();
        mine = new Feed();
        find.setText("");
        feedback.setText("");
        feedback.setVisible(false);
    }

    private void render()
    {
        Feed current = feed();
        Page page = clan.current(owner) ? day : null;
        List<Drop> rows = page == null ? null : current.rows;
        showError(current.error);
        note.setText(page == null ? "" : page.summary);
        note.setToolTipText(page == null ? null : page.total);
        String query = Names.normalize(find.getText());
        fill(() -> {
            if (rows == null)
            {
                if (current.loading) list.add(Theme.centered("Loading drops…"));
                return;
            }
            if (filter == Filter.ALL && query.isEmpty() && page.top != null) list.add(topCard(page.top));
            for (Drop d : rows)
            {
                if (matches(d) && d.contains(query)) list.add(row(d));
            }
            if (list.getComponentCount() == 0)
                list.add(Theme.centered(rows.isEmpty() ? "No drops logged yet." : "No matches in recent drops."));
        });
    }

    private boolean matches(Drop d)
    {
        switch (filter)
        {
            case MINE: return Names.same(d.rsn, clan.rsn());
            case RARE: return d.tier() != Theme.Tier.COMMON;
            case PETS: return d.tier() == Theme.Tier.PET;
            default: return true;
        }
    }

    private JPanel topCard(Drop d)
    {
        Card card = Theme.card(Theme.ACCENT);
        card.add(Theme.row(Theme.badge("CLAN TOP · 24H"), null, Theme.text(d.age(), Theme.SUB)));
        JPanel text = Theme.stack(1);
        text.add(Theme.bold(d.title(), Theme.TEXT));
        text.add(Theme.text(d.rsn + " · " + d.npc, Theme.SUB));
        JLabel value = Theme.bold(Dashboard.shortNumber(d.value) + (d.rarity > 0 ? "  " + DropRules.formatRarity(d.rarity) : ""), Theme.GOLD);
        text.add(value);
        card.add(Theme.row(icons.tile(d, 40), text, null));
        card.add(Theme.text(d.hasScreenshot() ? "Click to view the screenshot" : "Click for drop details", Theme.ACCENT_HI));
        return clickable(card, d);
    }

    private JPanel row(Drop d)
    {
        Card card = Theme.card(null);
        JPanel text = Theme.stack(1);
        text.add(Theme.bold(d.title(), Theme.TEXT));
        JLabel player = Theme.text(d.rsn + " · " + d.age(), Theme.SUB);
        JLabel pic = Theme.right(Theme.text(d.hasScreenshot() ? "pic" : "", Theme.ACCENT_HI));
        pic.setIcon(d.hasScreenshot() ? CAMERA : null);
        if (d.pet() && d.duplicate())
        {
            text.add(Theme.row(null, player, d.hasScreenshot() ? pic : null));
            text.add(Theme.row(null, Theme.text(d.location(), Theme.SUB), Theme.bold("Duplicate", Theme.GOLD)));
            card.add(Theme.row(icons.tile(d, 32), text, null));
            return clickable(card, d);
        }
        text.add(player);
        text.add(Theme.text(d.source(), Theme.FAINT));
        JPanel east = Theme.stack(1);
        east.add(Theme.right(Theme.bold(d.value > 0 ? Dashboard.shortNumber(d.value) : d.tier() == Theme.Tier.PET ? "Pet" : "", Theme.GOLD)));
        east.add(Theme.right(Theme.text(d.rarity > 0 ? DropRules.formatRarity(d.rarity) : "", d.tier().edge)));
        east.add(pic);
        card.add(Theme.row(icons.tile(d, 32), text, east));
        return clickable(card, d);
    }

    // The whole card opens the viewer. The tooltip carries the full,
    // possibly truncated, line and starts with fixed text so a remote
    // item name can never be read as tooltip HTML.
    private JPanel clickable(Card card, Drop d)
    {
        card.setToolTipText("Drop: " + d.summary());
        return Theme.onClick(card, () -> viewer.show(card, d));
    }

    private static final class Feed
    {
        boolean loading;
        long retryAt;
        String error;
        List<Drop> rows;
    }

    static final class Page
    {
        final List<Drop> rows = new ArrayList<>();
        final String summary;
        final String total;
        final Drop top;

        Page(JsonObject result)
        {
            long count = Supabase.longOr(result, "day_count", -1);
            long gp = Supabase.longOr(result, "day_gp", -1);
            if (count < 0 || gp < 0 || result.getAsJsonArray("recent").size() > 50)
                throw new IllegalArgumentException("Incomplete drop feed");
            summary = "Clan 24h · " + count + " · " + Dashboard.shortNumber(gp) + " GP";
            total = "Whole clan in the last 24 hours · " + count + (count == 1 ? " drop · " : " drops · ")
                + DropRules.formatGp(gp) + " GP";
            top = Supabase.has(result, "top_drop") ? new Drop(result.getAsJsonObject("top_drop")) : null;
            for (JsonElement el : result.getAsJsonArray("recent")) rows.add(new Drop(el.getAsJsonObject()));
        }
    }

    /** One drops row, as the tab and the viewer need it. */
    static final class Drop
    {
        final String name;
        final String rsn;
        final String npc;
        final int id;
        final int quantity;
        final long value;
        final double rarity;
        final Instant at;
        final String screenshot;
        final String imageStatus;
        int sprite;
        private String resolved;

        Drop(JsonObject row)
        {
            name = Supabase.str(row, "item_name");
            rsn = Supabase.str(row, "rsn");
            npc = Supabase.str(row, "npc_name");
            id = Supabase.intOr(row, "item_id", 0);
            quantity = Supabase.intOr(row, "quantity", 1);
            value = Supabase.longOr(row, "ge_value", 0);
            rarity = Supabase.doubleOr(row, "rarity", 0);
            at = Supabase.instant(row, "occurred_at", null);
            // Drop rows are client-reported, so a screenshot link is only
            // honoured when it points into the plugin's own public bucket.
            boolean removed = Supabase.instant(row, "screenshot_removed_at", null) != null;
            String url = DropLogger.screenshotUrl(Supabase.str(row, "screenshot_url"));
            screenshot = !removed && DropLogger.isScreenshot(url) ? url : "";
            imageStatus = removed ? "Screenshot removed" : url.isEmpty() ? "No screenshot attached"
                : hasScreenshot() ? "Loading screenshot..." : "Screenshot unavailable";
        }

        String age() { return at == null ? "Time unknown" : Theme.timeAgo(at); }

        private boolean hasSource()
        {
            return !npc.isEmpty() && !npc.equals("Pet drop");
        }

        boolean needsPetLookup()
        {
            if (!pet()) return false;
            return unnamed() ? id > 0 || hasSource() : id <= 0;
        }

        // Presentation only. The original name and ID remain intact for historical rows.
        void resolve(PetCatalog pets)
        {
            if (!needsPetLookup()) return;
            if (unnamed())
            {
                sprite = id > 0 ? id : pets.bySource(npc);
                resolved = pets.name(sprite);
            }
            else
            {
                String label = title();
                sprite = pets.byName(label.substring(5, label.length() - 1));
            }
        }

        private boolean unnamed()
        {
            return name.equals("Pet") || name.equals("Pet (duplicate)");
        }

        private boolean duplicate()
        {
            return name.equals("Pet (duplicate)") || name.endsWith(" - duplicate)");
        }

        String title()
        {
            if (!pet()) return name;
            if (unnamed()) return resolved == null ? "Pet unidentified" : "Pet (" + resolved + ")";
            return name.replace(" - duplicate)", ")");
        }

        private String location()
        {
            return hasSource() ? npc : "Unknown source";
        }

        String source()
        {
            if (!pet()) return npc;
            return duplicate() ? "Duplicate · " + location() : location();
        }

        boolean contains(String query)
        {
            return query.isEmpty() || Names.normalize(name).contains(query)
                || Names.normalize(title()).contains(query) || Names.normalize(source()).contains(query)
                || Names.normalize(npc).contains(query) || Names.normalize(rsn).contains(query);
        }

        // "Item (1,234,567 GP) [1/512]", for the row tooltip.
        String summary()
        {
            return title() + (pet() && duplicate() ? " (duplicate)" : "") + (value > 0 ? " (" + DropRules.formatGp(value) + " GP)" : "")
                + (rarity > 0 ? " [" + DropRules.formatRarity(rarity) + "]" : "");
        }

        boolean hasScreenshot()
        {
            return !screenshot.isEmpty();
        }

        boolean pet()
        {
            return value == 0 && (name.equals("Pet") || (name.startsWith("Pet (") && name.endsWith(")")));
        }

        Theme.Tier tier()
        {
            if (pet()) return Theme.Tier.PET;
            if ((rarity > 0 && rarity <= 0.001) || value >= 100_000_000L) return Theme.Tier.MEGA;
            if ((rarity > 0 && rarity <= 0.01) || value >= 10_000_000L) return Theme.Tier.RARE;
            return Theme.Tier.COMMON;
        }
    }

    // A tiny camera, drawn so it needs no asset or font glyph.
    private static final Icon CAMERA = new Icon()
    {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y)
        {
            Graphics2D g2 = Theme.smooth(g);
            g2.setColor(Theme.ACCENT_HI);
            g2.fillRoundRect(x, y + 2, 11, 8, 3, 3);
            g2.fillRect(x + 3, y, 5, 3);
            g2.setColor(Theme.SURFACE);
            g2.fillOval(x + 3, y + 3, 5, 5);
            g2.dispose();
        }

        @Override
        public int getIconWidth()
        {
            return 11;
        }

        @Override
        public int getIconHeight()
        {
            return 10;
        }
    };
}
