package com.github.orgonag.fbclan.drops;

import com.github.orgonag.fbclan.FinalBossConfig;
import com.github.orgonag.fbclan.clan.ClanContent;
import com.github.orgonag.fbclan.core.ApiResult;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.core.Supabase;
import com.github.orgonag.fbclan.drops.DropStatus.Result;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.events.ChatMessage;
import net.runelite.client.RuneLite;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import net.runelite.client.party.PartyMember;
import net.runelite.client.party.PartyService;
import net.runelite.client.ui.DrawManager;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * The drop pipeline. An item is logged when it is <b>valuable</b> (GE
 * price of a single item at or above the threshold), <b>rare</b> (1 in X or rarer from
 * this source AND worth the rare minimum), on the clan's <b>notable</b>
 * list, or a <b>pet</b>; never when it is on the clan's <b>ignored</b>
 * list. It then optionally grabs an annotated
 * screenshot and fans out to the clan drop log and the user's Discord
 * webhook. Also serves the drop-log tab's recent rows.
 */
@Slf4j
@Singleton
public class DropLogger
{
    private static final String BUCKET = "drop-screenshots";
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
    private static final Pattern SCREENSHOT_FILE = Pattern.compile(ID + "\\.png");
    private static final JsonPrimitive CONFLICT = new JsonPrimitive("conflict");
    private static final JsonPrimitive NOT_FOUND = new JsonPrimitive("not_found");

    private final DropOutbox outbox = new DropOutbox(RuneLite.RUNELITE_DIR.toPath().resolve("finalboss-outbox"));
    private final DropStatus status;
    private final AtomicBoolean flushing = new AtomicBoolean();
    private Session scanned; // Only accessed by the active flush.
    private final Map<String, String> retryAfter = new HashMap<>(); // Only accessed by the active flush.
    // Rows waiting for the next rendered frame; one screenshot covers all of them.
    private final List<JsonObject> awaitingFrame = new ArrayList<>();
    private Session frameOwner;
    private final Client client;
    private final FinalBossConfig config;
    private final Clan clan;
    private final ClanContent content;
    private final DropRates rates;
    private final Supabase db;
    private final ItemManager itemManager;
    private final DrawManager drawManager;
    private final PartyService partyService;
    private final ScheduledExecutorService executor;
    private final okhttp3.OkHttpClient http;
    // Pet attribution state; client thread only.
    private String lastSource;
    private int lastSourceTick = Integer.MIN_VALUE / 2;
    private String petMessage;
    private int petTick = -1;
    private long petLogin;
    private String petSource;
    private int petItem;
    private int newItemId;
    private int newItemTick = -1;
    private Map<Integer, Integer> inventoryCounts = Collections.emptyMap();

    @Inject
    public DropLogger(Client client, FinalBossConfig config, Clan clan, ClanContent content, DropRates rates,
                      Supabase db, ItemManager itemManager, DrawManager drawManager, PartyService partyService,
                      ScheduledExecutorService executor, okhttp3.OkHttpClient http)
    {
        this.client = client;
        this.config = config;
        this.clan = clan;
        this.status = new DropStatus(clan);
        this.content = content;
        this.rates = rates;
        this.db = db;
        this.itemManager = itemManager;
        this.drawManager = drawManager;
        this.partyService = partyService;
        this.executor = executor;
        this.http = http.newBuilder().followRedirects(false).callTimeout(20, TimeUnit.SECONDS).build();
    }

    // A file in the plugin's own screenshot bucket. The drop viewer opens nothing else.
    public static boolean isScreenshot(String url)
    {
        String prefix = Supabase.publicUrl(BUCKET, "");
        return url != null && url.startsWith(prefix) && SCREENSHOT_FILE.matcher(url.substring(prefix.length())).matches();
    }

    // ------------------------------------------------------------ inputs

    // `source` is what was killed or opened (NPC, raid, chest). Each kind
    // of loot reaches here from exactly one event (see FinalBossPlugin).
    // Client thread.
    public void onLoot(String source, Collection<ItemStack> items)
    {
        Session session = clan.snapshot();
        if (!clan.current(session) || !config.enableDropLogging())
        {
            return;
        }
        long threshold = Math.max(config.dropThresholdGp(), DropRules.MIN_THRESHOLD_GP);
        int rareDenominator = config.rareDropThreshold();
        long rareMin = Math.max(0, config.rareDropMinValueGp());
        Set<String> notable = content.notableItems();
        Set<String> ignored = content.ignoredItems();
        String display = DropRules.displaySource(source);
        lastSource = display;
        lastSourceTick = client.getTickCount();
        if (petTick >= 0 && petSource == null && lastSourceTick - petTick <= 1) petSource = display;

        List<Drop> drops = new ArrayList<>();
        for (ItemStack stack : items)
        {
            int id = stack.getId();
            int qty = stack.getQuantity();
            if (qty <= 0) continue;
            long unitPrice = itemManager.getItemPrice(id);
            long value = unitPrice * qty;
            String name = itemManager.getItemComposition(id).getName();
            // The clan's ignore list beats every rule, the notable list included.
            String key = Names.normalize(name);
            if (ignored.contains(key)) continue;
            boolean blocked = DropRules.neverLogged(name);
            // One item must pass on its own: a stack of runes or seeds never
            // becomes "valuable" through quantity.
            boolean valuable = !blocked && unitPrice >= threshold;
            boolean isNotable = notable.contains(key);
            // The rate table is only consulted for items that could be logged
            // (or labelled): most loot is common and cheap.
            if (!valuable && !isNotable && (blocked || value < rareMin)) continue;
            OptionalDouble rarity = rates.rarity(display, id, qty);
            boolean rare = !blocked && DropRules.rare(rarity, rareDenominator) && value >= rareMin;
            if (valuable || rare || isNotable)
            {
                drops.add(new Drop(name, id, value, qty, rarity.isPresent() ? rarity.getAsDouble() : null));
            }
        }
        if (!drops.isEmpty()) dispatch(session, display, drops);
    }

    // Pets only announce themselves in chat. Untradeable, so they bypass
    // the value rules. The message, the loot, the follower and a backpack
    // item can arrive in any order, so a pet is settled two ticks after
    // its message (onTick). Its source is the loot within a tick of the
    // message, its item the one untradeable that appeared within a tick
    // of it: whichever came first, taken when it arrives. Client thread.
    public void onChatMessage(ChatMessage event)
    {
        if (event.getType() != ChatMessageType.GAMEMESSAGE || !DropRules.isPetMessage(event.getMessage())) return;
        petMessage = event.getMessage();
        petTick = client.getTickCount();
        petLogin = clan.snapshot().getGeneration();
        petSource = petTick - lastSourceTick <= 1 ? lastSource : null;
        petItem = petTick - newItemTick <= 1 ? newItemId : 0;
    }

    // Notes an untradeable item that just appeared: a backpack pet. Client thread.
    public void onInventoryChanged(ItemContainer inventory)
    {
        Map<Integer, Integer> now = new HashMap<>();
        for (Item item : inventory.getItems())
        {
            if (item.getId() > 0) now.merge(item.getId(), item.getQuantity(), Integer::sum);
        }
        int added = 0;
        for (Map.Entry<Integer, Integer> e : now.entrySet())
        {
            if (e.getValue() > inventoryCounts.getOrDefault(e.getKey(), 0)
                && !itemManager.getItemComposition(e.getKey()).isTradeable())
            {
                // Two at once: no telling which is the pet.
                added = added == 0 ? e.getKey() : -1;
            }
        }
        inventoryCounts = now;
        if (added == 0) return;
        newItemId = added;
        newItemTick = client.getTickCount();
        if (petTick >= 0 && petItem == 0 && newItemTick - petTick <= 1) petItem = added;
    }

    // Settles a waiting pet. The name comes from the new follower, or for
    // a backpack pet from its item (else it is logged unnamed). Client thread.
    public void onTick()
    {
        if (petTick < 0 || client.getTickCount() - petTick < 2) return;
        String message = petMessage;
        petTick = -1;
        // Still the login that got the message.
        Session session = clan.snapshot();
        if (!clan.current(session) || !config.enableDropLogging() || session.getGeneration() != petLogin) return;
        String source = petSource != null ? petSource : "Pet drop";
        String name = "Pet";
        int itemId = 0;
        if (DropRules.isDuplicatePet(message))
        {
            name = "Pet (duplicate)";
        }
        else if (DropRules.isFollowerPet(message))
        {
            NPC follower = client.getFollower();
            if (follower != null && follower.getName() != null) name = "Pet (" + follower.getName() + ")";
        }
        else if (petItem > 0)
        {
            itemId = petItem;
            name = "Pet (" + itemManager.getItemComposition(itemId).getName() + ")";
        }
        dispatch(session, source, Collections.singletonList(new Drop(name, itemId, 0, 1, null)));
    }

    // ------------------------------------------------------------ reads

    // One snapshot: newest 50 eligible rows plus the whole clan's rolling day.
    public JsonObject recent(Session session, boolean mine)
    {
        if (!clan.current(session)) throw new IllegalStateException("Login changed");
        String query = "limit=1";
        if (mine) query += "&p_rsn=" + URLEncoder.encode(Names.normalize(session.getRsn()), StandardCharsets.UTF_8);
        JsonArray result = db.getOrNull("rpc/fb_drop_feed", query);
        if (result == null || result.size() != 1) throw new IllegalStateException("Drop feed unavailable");
        return result.get(0).getAsJsonObject();
    }

    public static String screenshotUrl(String path)
    {
        return SCREENSHOT_FILE.matcher(path).matches() ? Supabase.publicUrl(BUCKET, path) : path;
    }

    public boolean logging() { return config.enableDropLogging(); }
    public DropStatus status() { return status; }

    // ------------------------------------------------------------ pipeline

    private void dispatch(Session session, String source, List<Drop> drops)
    {
        String worldType = clan.onStandardWorld() ? "standard" : "special";
        String occurred = Instant.now().toString();
        List<JsonObject> rows = new ArrayList<>();
        for (Drop d : drops)
        {
            JsonObject row = new JsonObject();
            row.addProperty("event_id", UUID.randomUUID().toString());
            row.addProperty("rsn", session.getRsn()); row.addProperty("npc_name", source);
            row.addProperty("item_name", d.name); row.addProperty("item_id", d.itemId);
            row.addProperty("ge_value", d.value); row.addProperty("quantity", d.quantity);
            row.addProperty("world_type", worldType); row.addProperty("occurred_at", occurred);
            if (d.rarity != null && d.rarity > 0 && d.rarity <= 1) row.addProperty("rarity", d.rarity);
            rows.add(row);
        }
        executor.submit(() -> {
            // Saved even if the player has since logged out; flush sends it at their next login.
            for (JsonObject row : rows)
            {
                try
                {
                    synchronized (outbox)
                    {
                        outbox.add(session, row);
                        status.record(session, Result.QUEUED);
                    }
                }
                catch (IOException e)
                {
                    status.record(session, Result.UNSAVED);
                    log.warn("Could not persist a drop for retry ({})", e.getClass().getSimpleName());
                }
            }
            flush();
        });
        // Screenshots are optional enrichment; no rendered frame is needed to
        // save a drop. Loot from two kills in the same tick shares one frame.
        if (!screenshotting(session)) return;
        synchronized (awaitingFrame)
        {
            boolean pending = frameOwner == session;
            if (!pending) awaitingFrame.clear();
            frameOwner = session;
            awaitingFrame.addAll(rows);
            if (pending) return;
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        List<String> party = partyNames();
        drawManager.requestNextFrameListener(frame -> {
            List<JsonObject> batch;
            synchronized (awaitingFrame)
            {
                // A previous login's listener must not consume the new character's frame.
                if (frameOwner != session) return;
                frameOwner = null;
                batch = new ArrayList<>(awaitingFrame);
                awaitingFrame.clear();
            }
            if (!screenshotting(session)) return;
            if (batch.size() > 64 || System.nanoTime() > deadline)
            {
                status.record(session, Result.PHOTO_FAILED);
                return;
            }
            BufferedImage copy = new BufferedImage(frame.getWidth(null), frame.getHeight(null), BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = copy.createGraphics();
            try { graphics.drawImage(frame, 0, 0, null); } finally { graphics.dispose(); }
            executor.submit(() -> {
                if (!screenshotting(session)) return;
                byte[] png = encodeScreenshot(copy, party);
                boolean saved = png != null && uploadScreenshot(session, batch, png);
                if (screenshotting(session)) status.record(session, saved ? Result.PHOTO_OK : Result.PHOTO_FAILED);
            });
        });
    }

    private boolean screenshotting(Session session)
    {
        return clan.current(session) && config.enableDropLogging() && config.enableDropScreenshots();
    }

    private ApiResult submit(Session session, JsonObject row)
    {
        JsonObject payload = new JsonObject();
        payload.add("p_row", row);
        return clan.write(session, "fb_submit_drop", payload);
    }

    // First and duplicate submissions return the stored row UUID, distinct from the event id.
    private static boolean saved(ApiResult result)
    {
        return result.acknowledged() && ID.matcher(Supabase.str(result.object(), "id")).matches();
    }

    /** Worker only; retry all pending drops for this verified profile. */
    public void flush()
    {
        Session session = clan.snapshot();
        if (!clan.current(session) || !flushing.compareAndSet(false, true)) return;
        try
        {
            // Show a paused backlog once per login, without uploading or altering files.
            boolean enabled = logging();
            if (!enabled && scanned == session) return;
            List<JsonObject> pending;
            synchronized (outbox)
            {
                pending = outbox.pending(session, enabled);
                scanned = session;
                status.pending(session, pending.size());
            }
            if (!enabled) return;
            // Resume beyond repeated refusals even when directory order changes between scans.
            String after = retryAfter.getOrDefault(session.getProfile(), "");
            pending.sort(Comparator.comparing((JsonObject r) -> Supabase.str(r, "event_id").compareTo(after) <= 0)
                .thenComparing(r -> Supabase.str(r, "event_id")));
            int unexplained = 0;
            for (JsonObject row : pending)
            {
                if (!clan.current(session) || !config.enableDropLogging()) return;
                ApiResult result = submit(session, row);
                JsonObject reply = result.object();
                String id = Supabase.str(row, "event_id");
                if (saved(result))
                {
                    outbox.remove(id);
                    status.record(session, Result.CONFIRMED);
                    if (clan.current(session) && config.enableDropLogging()) discord(row);
                }
                else if (reply != null && CONFLICT.equals(reply.get("status"))
                    && (result.delivered() || (result.getHttpStatus() == 409 && result.getError() == null)))
                {
                    outbox.reject(id);
                    status.record(session, Result.CONFLICT);
                    log.warn("Drop event conflict saved locally for inspection");
                }
                else
                {
                    // A missing or unfamiliar receipt never retires the event.
                    if (result.retryable() || result.getHttpStatus() == 401) return;
                    if (++unexplained >= 3)
                    {
                        retryAfter.put(session.getProfile(), id);
                        return;
                    }
                    continue;
                }
                unexplained = 0;
            }
            retryAfter.remove(session.getProfile());
        }
        catch (IOException | RuntimeException e) { log.warn("Drop retry failed ({})", e.getClass().getSimpleName()); }
        finally { flushing.set(false); }
    }

    // A failed personal webhook must not interrupt the durable clan queue.
    private void discord(JsonObject row)
    {
        String url = config.discordWebhookUrl();
        if (url == null || url.isEmpty()) return;
        if (!url.startsWith("https://discord.com/api/webhooks/") && !url.startsWith("https://discordapp.com/api/webhooks/"))
        {
            log.warn("Discord webhook URL is not a Discord webhook, skipping");
            return;
        }
        long gp = Supabase.longOr(row, "ge_value", 0);
        double rarity = Supabase.doubleOr(row, "rarity", 0);
        String value = gp > 0 ? " (" + DropRules.formatGp(gp) + " GP)" : "";
        String rate = rarity > 0 ? " [" + DropRules.formatRarity(rarity) + "]" : "";
        JsonObject embed = new JsonObject();
        embed.addProperty("title", Supabase.str(row, "rsn") + " received a drop!");
        embed.addProperty("description", Supabase.str(row, "item_name") + value + rate + " from " + Supabase.str(row, "npc_name"));
        embed.addProperty("color", 0xFFD700);
        JsonArray embeds = new JsonArray();
        embeds.add(embed);
        JsonObject payload = new JsonObject();
        payload.add("embeds", embeds);
        try (Response response = http.newCall(new Request.Builder().url(url)
            .post(RequestBody.create(JSON, payload.toString())).build()).execute())
        {
            if (!response.isSuccessful()) log.warn("Discord webhook failed: {}", response.code());
        }
        catch (IOException | RuntimeException e) { log.warn("Discord webhook error"); }
    }

    // ------------------------------------------------------------ screenshots

    private boolean uploadScreenshot(Session session, List<JsonObject> rows, byte[] png)
    {
        if (!screenshotting(session)) return false;
        StringJoiner ids = new StringJoiner(",");
        for (JsonObject row : rows) ids.add(Supabase.str(row, "event_id"));
        String events = ids.toString();
        ApiResult result = clan.screenshot(session, events, png);
        if (result.getHttpStatus() != 404 || result.object() == null || !NOT_FOUND.equals(result.object().get("status")))
            return result.acknowledged();
        // The frame arrived before the drop(s). Replay the original event IDs without touching the outbox.
        for (JsonObject row : rows)
        {
            if (!screenshotting(session) || !saved(submit(session, row))) return false;
        }
        return screenshotting(session) && clan.screenshot(session, events, png).acknowledged();
    }

    // `image` is this drop's own copy of the frame; the party line is drawn onto it.
    private byte[] encodeScreenshot(BufferedImage image, List<String> party)
    {
        try
        {
            Graphics2D g = image.createGraphics();
            if (!party.isEmpty())
            {
                String line = "Party members: " + String.join(", ", party);
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
                FontMetrics fm = g.getFontMetrics();
                g.setColor(new Color(0, 0, 0, 160));
                g.fillRect(6, 8, fm.stringWidth(line) + 8, fm.getHeight() + 4);
                g.setColor(Color.WHITE);
                g.drawString(line, 10, 10 + fm.getAscent());
            }
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(out))
            {
                if (!ImageIO.write(image, "png", stream)) return null;
            }
            return out.size() <= 8 * 1024 * 1024 ? out.toByteArray() : null;
        }
        catch (IOException | RuntimeException e)
        {
            log.warn("Failed to encode drop screenshot");
            return null;
        }
    }

    // Names of the local RuneLite party, already visible to everyone in
    // it; no party identifiers leave the client.
    private List<String> partyNames()
    {
        List<String> names = new ArrayList<>();
        if (partyService.isInParty())
        {
            for (PartyMember m : partyService.getMembers())
            {
                if (m.getDisplayName() != null && !m.getDisplayName().isEmpty())
                {
                    names.add(m.getDisplayName());
                }
            }
        }
        return names;
    }

    @Value
    private static class Drop
    {
        String name;
        int itemId;
        long value;
        int quantity;
        Double rarity;
    }
}
