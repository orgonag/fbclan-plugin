package com.github.orgonag.fbclan.lfg;

import com.github.orgonag.fbclan.FinalBossConfig;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.clan.ClanChannel;
import net.runelite.api.clan.ClanChannelMember;
import net.runelite.client.callback.ClientThread;

/**
 * The live state behind the LFG tab: the poll, the cached
 * snapshot and every write. Each fetched snapshot goes to the
 * {@link PartyNotifier}; the tab only renders what this holds. All poll
 * and write work runs on the plugin's single worker thread, one job at a
 * time.
 */
@Slf4j
@Singleton
public class PartyBoard
{
    // ASAP first (newest first), then scheduled by start time, then
    // scheduled posts whose start has passed (they linger up to 3 h).
    public static final Comparator<Party> ORDER = (a, b) -> {
        int byGroup = Integer.compare(group(a), group(b));
        if (byGroup != 0) return byGroup;
        int byStart = a.isScheduled() ? a.getScheduledFor().compareTo(b.getScheduledFor()) : 0;
        return byStart != 0 ? byStart : b.getCreatedAt().compareTo(a.getCreatedAt());
    };
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH);

    public interface Listener
    {
        // Executor or client thread; the tab hops to the EDT.
        void onChanged();
    }

    private final Client client;
    private final ClientThread clientThread;
    private final FinalBossConfig config;
    private final Clan clan;
    private final PartyApi api;
    private final PartyNotifier notifications;
    private final ScheduledExecutorService executor;

    private volatile List<Party> parties = Collections.emptyList();
    private volatile List<FormedParty> formed = Collections.emptyList();
    private volatile Set<String> online = Collections.emptySet();
    private volatile boolean loaded; // A fetch has worked since start().
    private volatile boolean watched; // The LFG tab is on screen.
    private int quietTicks; // Polls skipped since the last fetch. Executor only.
    private volatile Listener listener = () -> {};
    private volatile boolean enabled;
    private volatile long epoch;
    private volatile String refreshError;
    private ScheduledFuture<?> poll;
    private final AtomicBoolean writing = new AtomicBoolean();

    @Inject
    public PartyBoard(Client client, ClientThread clientThread, FinalBossConfig config, Clan clan, PartyApi api,
                      PartyNotifier notifications, @Named("finalboss") ScheduledExecutorService executor)
    {
        this.client = client;
        this.clientThread = clientThread;
        this.config = config;
        this.clan = clan;
        this.api = api;
        this.notifications = notifications;
        this.executor = executor;
    }

    // ------------------------------------------------------------ reads

    public void setListener(Listener listener)
    {
        this.listener = listener;
    }

    public List<Party> parties()
    {
        return parties;
    }

    public List<FormedParty> formed()
    {
        return formed;
    }

    // Clan members currently in the clan channel, as Names.player keys.
    public Set<String> online()
    {
        return online;
    }

    public int world()
    {
        return enabled ? client.getWorld() : 0;
    }

    public boolean loaded()
    {
        return loaded;
    }

    public void watch(boolean on)
    {
        watched = on;
    }

    public String refreshError()
    {
        return refreshError;
    }

    public boolean isBusy()
    {
        return writing.get();
    }

    // True while the board is polling (verified, LFG on).
    public boolean running()
    {
        return enabled;
    }

    // Every post this player hosts, in ORDER.
    public List<Party> mine()
    {
        String rsn = clan.rsn();
        List<Party> out = new ArrayList<>();
        for (Party p : parties)
        {
            if (p.isHostedBy(rsn)) out.add(p);
        }
        out.sort(ORDER);
        return out;
    }

    // This player's ASAP post, else null.
    public Party mineAsap()
    {
        for (Party p : mine())
        {
            if (!p.isScheduled()) return p;
        }
        return null;
    }

    // "ASAP", or the start in the player's time zone: "Sat 20:00".
    public static String when(Instant at)
    {
        return at == null ? "ASAP" : DAY_TIME.withZone(ZoneId.systemDefault()).format(at);
    }

    private static int group(Party p)
    {
        if (!p.isScheduled()) return 0;
        return Instant.now().isAfter(p.getScheduledFor()) ? 2 : 1;
    }

    // ------------------------------------------------------------ lifecycle

    public synchronized void start()
    {
        if (!config.enableLfg() || poll != null) return;
        enabled = true;
        // Fixed delay: a computer waking from sleep must not replay every poll it missed.
        poll = executor.scheduleWithFixedDelay(() -> {
            try
            {
                if (!loaded || due()) refresh();
            }
            catch (Exception e)
            {
                log.warn("LFG poll error", e);
            }
        }, 0, 30, TimeUnit.SECONDS);
    }

    // Every 30 s while the tab is open or the player is in a party, or in a formed one that can
    // still re-open. Otherwise every minute.
    private boolean due()
    {
        String rsn = clan.rsn();
        Instant now = Instant.now();
        boolean live = watched
            || parties.stream().anyMatch(p -> p.isHostedBy(rsn) || p.applicantFor(rsn) != null)
            || formed.stream().anyMatch(f -> f.includes(rsn) && f.canReopen(now));
        return ++quietTicks >= (live ? 1 : 2);
    }

    public synchronized void stop()
    {
        enabled = false;
        loaded = false;
        epoch++;
        online = Collections.emptySet();
        refreshError = null;
        if (poll != null)
        {
            poll.cancel(true);
            poll = null;
        }
        notifications.reset();
        parties = Collections.emptyList();
        formed = Collections.emptyList();
    }

    // ------------------------------------------------------------ poll and writes

    // Executor. A failed fetch leaves the snapshot alone: an outage must
    // never read as "every party was disbanded".
    public void refresh()
    {
        Session session = clan.snapshot();
        long capturedEpoch = epoch;
        if (!enabled || !config.enableLfg() || !clan.current(session)) return;
        quietTicks = 0;
        clientThread.invokeLater(() -> { if (enabled && capturedEpoch == epoch && clan.current(session)) readClient(); });
        PartyApi.Snapshot fetched = api.fetch();
        // Under the lock: stop() must not land between the check and the commit.
        synchronized (this)
        {
            if (!enabled || capturedEpoch != epoch || !clan.current(session)) return;
            if (fetched == null)
            {
                refreshError = "Board unavailable. Anything shown may be out of date.";
            }
            else
            {
                refreshError = null;
                loaded = true;
                parties = fetched.getParties();
                formed = fetched.getFormed();
                notifications.onSnapshot(parties, formed, session, online);
            }
        }
        listener.onChanged();
    }

    // One write at a time, on the executor. The action returns null when
    // done, else the server's reason ("Party is full"), or "" when there
    // is no readable reason; `onError` then gets the reason or `failure`.
    public void run(Function<Session, String> action, String failure, Consumer<String> onError)
    {
        Session session = clan.snapshot();
        long capturedEpoch = epoch;
        if (!enabled || !config.enableLfg() || !clan.current(session))
        {
            onError.accept("That didn't go through. Wait a moment and try again.");
            return;
        }
        if (!writing.compareAndSet(false, true)) return; // A second press. The first one is still on its way.
        listener.onChanged();
        executor.submit(() -> {
            try
            {
                String outcome = "";
                try
                {
                    if (enabled && capturedEpoch == epoch && config.enableLfg() && clan.current(session)) outcome = action.apply(session);
                }
                catch (RuntimeException e)
                {
                    log.warn("LFG action failed", e);
                }
                if (enabled && capturedEpoch == epoch && clan.current(session))
                {
                    onError.accept(outcome == null ? null : outcome.isEmpty() ? failure : outcome);
                    refresh();
                }
            }
            finally
            {
                // Last: until the new list is in, the buttons would act on the old one.
                writing.set(false);
                listener.onChanged();
            }
        });
    }

    // Inside run(): the player leaving (or withdrawing). Recorded first so
    // the snapshot that follows the write doesn't announce it back to them
    // as a kick (kept even if the reply is lost: it may still have landed).
    public String leave(Session session, String partyId)
    {
        notifications.expectSelfLeave(partyId);
        return api.leave(session, partyId);
    }

    // Inside run(): the host kicking someone, so it isn't reported as them leaving.
    public String kick(Session session, String partyId, String rsn)
    {
        notifications.expectKick(partyId, rsn);
        return api.kick(session, partyId, rsn);
    }

    // Inside run(): the same two from a formed party, which the server
    // re-opens under its old id, so they're recorded against that id.
    public String leaveFormed(Session session, FormedParty f)
    {
        notifications.expectSelfLeave(f.getPartyId());
        return api.leaveFormed(session, f.getId());
    }

    public String kickFormed(Session session, FormedParty f, String rsn)
    {
        notifications.expectKick(f.getPartyId(), rsn);
        return api.kickFormed(session, f.getId(), rsn);
    }

    // Client thread: who is in the clan channel.
    private void readClient()
    {
        Set<String> names = new HashSet<>();
        ClanChannel cc = client.getClanChannel();
        if (cc != null)
        {
            for (ClanChannelMember m : cc.getMembers())
            {
                if (m.getName() != null) names.add(Names.player(m.getName()));
            }
        }
        boolean changed = !online.equals(names);
        online = Collections.unmodifiableSet(names);
        if (changed) listener.onChanged();
    }
}
