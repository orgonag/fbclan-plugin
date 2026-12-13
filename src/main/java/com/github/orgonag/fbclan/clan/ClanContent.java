package com.github.orgonag.fbclan.clan;

import com.github.orgonag.fbclan.FinalBossConfig;
import com.github.orgonag.fbclan.core.Chat;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.core.Supabase;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Value;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.client.callback.ClientThread;

/**
 * Clan-curated, read-only content: announcements, the once-per-session
 * welcome message, event keyword, and notable and ignored item lists. All live in
 * Supabase tables written solely by the clan's sheet-sync script; the
 * plugin only reads them. Fetches run on the executor and fail soft,
 * keeping the previous value.
 */
@Singleton
public class ClanContent
{
    @Value
    public static class Announcement
    {
        String date;  // YYYY-MM-DD, may be blank
        String title;
        String body;  // newlines preserved
    }

    private static final int MAX_TITLE = 200;
    private static final int MAX_BODY = 10_000;
    private static final int MAX_WELCOME = 200;

    private final Supabase db;
    private final Clan clan;
    private final Client client;
    private final ClientThread clientThread;
    private final FinalBossConfig config;

    private volatile Set<String> notableItems = Collections.emptySet();
    private volatile Set<String> ignoredItems = Collections.emptySet();
    private volatile Activation activation = new Activation();

    // A late fetch or queued greeting must not mark a new activation complete.
    private static final class Activation
    {
        boolean notableLoaded;
        boolean ignoredLoaded;
        long nextRules;
        long nextKeyword;
        volatile Session keywordOwner;
        volatile String keyword = "";
        String welcome;
        String headline;
        Instant newsUntil;
        volatile boolean greeted;
    }

    @Inject
    public ClanContent(Supabase db, Clan clan, Client client, ClientThread clientThread, FinalBossConfig config)
    {
        this.db = db;
        this.clan = clan;
        this.client = client;
        this.clientThread = clientThread;
        this.config = config;
    }

    // Normalized item-name keys (see Names.normalize).
    public Set<String> notableItems()
    {
        return notableItems;
    }

    // Never logged and hidden from the feed, whatever the value. Same keys.
    public Set<String> ignoredItems()
    {
        return ignoredItems;
    }

    public void resetSession()
    {
        activation = new Activation();
    }

    String keyword(Session session)
    {
        Activation state = activation;
        return state.keywordOwner == session && clan.current(session) && config.showKeyword() ? state.keyword : "";
    }

    // ------------------------------------------------------------ fetches

    // The tab keeps its rendered list on failure. Only a successful empty result clears it.
    public List<Announcement> announcements()
    {
        JsonArray rows = db.getOrNull("announcements", "select=posted_at,title,body&order=posted_at.desc,sort_order.asc");
        if (rows == null) throw new IllegalStateException("Announcements unavailable");
        List<Announcement> out = new ArrayList<>();
        for (JsonElement el : rows)
        {
            JsonObject row = el.getAsJsonObject();
            String title = cap(Supabase.str(row, "title"), MAX_TITLE);
            String body = cap(Supabase.str(row, "body"), MAX_BODY);
            if (!title.isEmpty() || !body.isEmpty())
            {
                out.add(new Announcement(Supabase.str(row, "posted_at"), title, body));
            }
        }
        return out;
    }

    // Workers only. Startup and verification can overlap.
    public void loadMissing()
    {
        load(false);
    }

    // Only active members poll, including when the sidebar is closed.
    public void refresh()
    {
        load(true);
    }

    private synchronized void load(boolean refresh)
    {
        Activation state = activation;
        Session session = clan.snapshot();
        if (refresh && !clan.current(session)) return;
        long now = System.currentTimeMillis();
        boolean rulesDue = now >= state.nextRules;
        if (rulesDue) state.nextRules = now + TimeUnit.MINUTES.toMillis(15);
        if (rulesDue || !refresh && !state.ignoredLoaded)
        {
            Set<String> names = loadNames("ignored_items");
            if (names != null && state == activation)
            {
                ignoredItems = names;
                state.ignoredLoaded = true;
            }
        }
        if (rulesDue || !refresh && !state.notableLoaded)
        {
            Set<String> names = loadNames("notable_items");
            if (names != null && state == activation)
            {
                notableItems = names;
                state.notableLoaded = true;
            }
        }
        if (state != activation || !clan.current(session)) return;
        boolean keywordDue = config.showKeyword() && (state.keywordOwner != session || now >= state.nextKeyword);
        if (keywordDue || state.welcome == null && now >= state.nextKeyword) loadWelcome(state, session, keywordDue);
        if (!state.greeted && state.welcome != null && (!state.welcome.isEmpty() || !state.headline.isEmpty()))
            clientThread.invokeLater(() -> greet(state, session));
    }

    // A one-column name list as item keys; null when the fetch failed.
    private Set<String> loadNames(String table)
    {
        JsonArray rows = db.getOrNull(table, "select=name&order=name");
        if (rows == null)
        {
            return null;
        }
        Set<String> names = new HashSet<>();
        for (JsonElement el : rows)
        {
            String key = Names.normalize(Supabase.str(el.getAsJsonObject(), "name"));
            if (!key.isEmpty())
            {
                names.add(key);
            }
        }
        return Collections.unmodifiableSet(names);
    }

    private void loadWelcome(Activation state, Session session, boolean keywordDue)
    {
        state.nextKeyword = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(5);
        String columns = "message,news_headline,news_until" + (keywordDue ? ",event_keyword" : "");
        JsonArray rows = db.getOrNull("welcome_message", "select=" + columns + "&id=eq.1&limit=1");
        if (state != activation || !clan.current(session)) return;
        if (keywordDue)
        {
            if (state.keywordOwner != session) state.keyword = "";
            state.keywordOwner = session;
            if (rows != null)
            {
                String keyword = rows.size() == 0 ? "" : Supabase.str(rows.get(0).getAsJsonObject(), "event_keyword").trim();
                state.keyword = keyword.matches("[A-Za-z0-9 _-]{0,32}") ? keyword : "";
            }
        }
        // A server without the keyword column can still provide a greeting.
        if (state.welcome != null) return;
        if (rows == null) rows = db.getOrNull("welcome_message", "select=message&id=eq.1&limit=1");
        if (rows == null || state != activation || !clan.current(session)) return;
        JsonObject row = rows.size() == 0 ? new JsonObject() : rows.get(0).getAsJsonObject();
        state.welcome = cap(chatText(Supabase.str(row, "message")), MAX_WELCOME);
        state.headline = chatText(Supabase.str(row, "news_headline"));
        state.newsUntil = Supabase.instant(row, "news_until", Instant.EPOCH);
    }

    private static String chatText(String raw)
    {
        return Chat.localTimes(raw).replaceAll("<[^>]*>", "").replace("<", "").replace(">", "")
            .replaceAll("\\s+", " ").trim();
    }

    // ------------------------------------------------------------ welcome

    // Only the client thread can claim the greeting, just before it is posted.
    private boolean greet(Activation state, Session session)
    {
        if (state != activation || state.greeted || !clan.current(session)) return true;
        GameState gs = client.getGameState();
        if (gs == GameState.LOADING || gs == GameState.HOPPING || gs == GameState.CONNECTION_LOST) return false;
        if (gs != GameState.LOGGED_IN) return true;
        state.greeted = true;
        // Loading or hopping can keep a queued greeting past an event deadline.
        String line = state.welcome;
        if (!state.headline.isEmpty() && state.newsUntil.isAfter(Instant.now()))
            line = state.headline.length() <= 150 ? state.headline : "New clan news. Open the bell for details.";
        if (line.isEmpty()) return true;
        // Keep our own line out of the pet matcher.
        client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
            Chat.colored(config.chatColor(), "[Final Boss] " + line), null, false);
        return true;
    }

    private static String cap(String s, int max)
    {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
