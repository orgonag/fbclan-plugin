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
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Value;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.client.callback.ClientThread;

/**
 * Clan-curated, read-only content: announcements, the once-per-session
 * welcome message, and the notable and ignored item lists. All live in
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
        String welcome;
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

    // Workers only. Startup, verification and the drop feed can overlap.
    public synchronized void loadMissing()
    {
        Activation state = activation;
        if (!state.ignoredLoaded)
        {
            Set<String> names = loadNames("ignored_items");
            if (names != null)
            {
                ignoredItems = names;
                state.ignoredLoaded = true;
            }
        }
        if (!state.notableLoaded)
        {
            Set<String> names = loadNames("notable_items");
            if (names != null)
            {
                notableItems = names;
                state.notableLoaded = true;
            }
        }
        Session session = clan.snapshot();
        if (state != activation || !clan.current(session) || state.greeted) return;
        if (state.welcome == null) state.welcome = loadWelcome();
        if (state.welcome != null && !state.welcome.isEmpty())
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

    private String loadWelcome()
    {
        JsonArray rows = db.getOrNull("welcome_message", "select=message&id=eq.1&limit=1");
        if (rows == null) return null;
        // Remote text printed into the chatbox: strip anything that could
        // read as chat markup, collapse whitespace, cap the length.
        String raw = rows.size() == 0 ? "" : Supabase.str(rows.get(0).getAsJsonObject(), "message");
        String clean = raw.replaceAll("<[^>]*>", "").replace("<", "").replace(">", "")
            .replaceAll("\\s+", " ").trim();
        return cap(clean, MAX_WELCOME);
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
        // Keep our own line out of the pet matcher.
        client.addChatMessage(ChatMessageType.GAMEMESSAGE, "",
            Chat.colored(config.chatColor(), "[Final Boss] " + state.welcome), null, false);
        return true;
    }

    private static String cap(String s, int max)
    {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
