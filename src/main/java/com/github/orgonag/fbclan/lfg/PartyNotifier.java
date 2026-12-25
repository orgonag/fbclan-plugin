package com.github.orgonag.fbclan.lfg;

import com.github.orgonag.fbclan.FinalBossConfig;
import com.github.orgonag.fbclan.core.Chat;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.client.Notifier;
import net.runelite.client.callback.ClientThread;

/**
 * Turns two consecutive board snapshots into chat/desktop lines for the
 * local player: applications, accepts, kicks, leaves, members going
 * offline, moved starts, reminders, and posts forming, expiring or being
 * disbanded, plus the clan-wide new-post line. A snapshot diff needs no
 * server state, so an outage can't produce wrong lines. The player's own
 * leaves and kicks in this client are recorded just before they are sent (on
 * the same single worker thread as the poll), so they are never announced back.
 */
@Singleton
public class PartyNotifier
{
    // An ASAP member missing from clan chat this long is reported offline;
    // a world hop or a slow login doesn't count.
    private static final Duration OFFLINE_GRACE = Duration.ofMinutes(3);
    // The server sweeps at a post's expiry; this poll can land a little
    // later on a slow PC clock.
    private static final Duration EXPIRY_SLACK = Duration.ofMinutes(2);

    private final Client client;
    private final ClientThread clientThread;
    private final FinalBossConfig config;
    private final Clan clan;
    private final Notifier notifier;

    private volatile long generation;
    // Guarded by `this`.
    private Map<String, Party> previous = Collections.emptyMap();
    private Set<String> previousFormed = Collections.emptySet();
    // The live party each listed formed row came from (party id -> row).
    private Map<String, FormedParty> previousFormedFrom = Collections.emptyMap();
    private boolean primed;
    // The player's own leaves (party id) and kicks (party id + name).
    private final Set<String> selfLeft = new HashSet<>();
    private final Set<String> kicked = new HashSet<>();
    // Keep only delivered, imminent reminders across reconnects, scoped to the character.
    private final Map<String, Instant> startingSoon = new HashMap<>();
    private final Set<String> unfilled = new HashSet<>();
    // ASAP members of the player's own posts (party id + name).
    private final Set<String> seenOnline = new HashSet<>();
    private final Map<String, Instant> missingSince = new HashMap<>();
    private final Set<String> reportedOffline = new HashSet<>();

    @Inject
    public PartyNotifier(Client client, ClientThread clientThread, FinalBossConfig config, Clan clan, Notifier notifier)
    {
        this.client = client;
        this.clientThread = clientThread;
        this.config = config;
        this.clan = clan;
        this.notifier = notifier;
    }

    // Board stopped: forget the snapshot and drop queued chat lines.
    public synchronized void reset()
    {
        generation++;
        previous = Collections.emptyMap();
        previousFormed = Collections.emptySet();
        previousFormedFrom = Collections.emptyMap();
        primed = false;
        selfLeft.clear();
        kicked.clear();
        unfilled.clear();
        seenOnline.clear();
        missingSince.clear();
        reportedOffline.clear();
    }

    // Recorded on the executor just before the write; the snapshot taken
    // right after it (same thread, so nothing runs in between) settles it.
    synchronized void expectSelfLeave(String partyId)
    {
        selfLeft.add(partyId);
    }

    synchronized void expectKick(String partyId, String rsn)
    {
        kicked.add(member(partyId, rsn));
    }

    private static String member(String partyId, String rsn)
    {
        return partyId + "|" + Names.normalize(rsn);
    }

    // Executor, after each successful fetch. `online`: Names.player keys in
    // clan chat, empty when the client can't tell.
    void onSnapshot(List<Party> now, List<FormedParty> formedNow, Session session, Set<String> online)
    {
        if (!clan.current(session)) return;
        String rsn = session.getRsn();
        Map<String, Party> nowById = new HashMap<>();
        for (Party p : now)
        {
            nowById.put(p.getId(), p);
        }
        Set<String> formedIds = new HashSet<>();
        Map<String, FormedParty> formedFrom = new HashMap<>();
        for (FormedParty f : formedNow)
        {
            formedIds.add(f.getId());
            if (f.getPartyId() != null) formedFrom.put(f.getPartyId(), f);
        }
        List<String> messages = new ArrayList<>();
        List<String> announcements = new ArrayList<>();
        synchronized (this)
        {
            if (primed)
            {
                Set<String> reopened = reopened(nowById);
                diff(previous, nowById, rsn, formedFrom, reopened, messages);
                newPosts(previous, now, reopened, announcements);
                reopenLines(reopened, nowById, rsn, messages);
                offline(now, rsn, online, messages);
                for (FormedParty f : formedNow)
                {
                    if (!previousFormed.contains(f.getId()) && f.includes(rsn))
                    {
                        messages.add((f.isHostedBy(rsn) ? "Your" : f.getHostRsn() + "'s") + " " + f.title()
                            + " party has formed" + world(f.getWorld()) + ": " + f.roster() + ".");
                    }
                }
            }
            else
            {
                // Establish the baseline without replaying earlier activity.
                offline(now, rsn, online, new ArrayList<>());
                // Except what still needs the host: people may have applied while they were away.
                for (Party p : now)
                {
                    int waiting = p.isHostedBy(rsn) ? p.pending().size() : 0;
                    if (waiting > 0) messages.add(waiting + (waiting == 1 ? " player is" : " players are") + " waiting on your " + p.title() + " party.");
                }
            }
            // This snapshot already reflects every recorded leave/kick.
            selfLeft.clear();
            kicked.clear();
            previous = nowById;
            previousFormed = formedIds;
            previousFormedFrom = formedFrom;
            reminders(now, session, messages);
            primed = true;
        }
        if (!clan.current(session)) return;
        messages.forEach(message -> deliver(session, message));
        // A sub-option of chat notifications: off there means no LFG chat lines at all.
        if (config.lfgPartyNotifications() && config.lfgNewPostAnnouncements()) announcements.forEach(message -> chat(session, message));
    }

    // Posts that appeared since the last poll, the player's own included
    // so everyone sees the same line: "Example Host created a party of 4 for
    // TOB (ASAP)." Posts made while this player was offline are on the
    // board already and aren't replayed.
    private static void newPosts(Map<String, Party> prev, List<Party> now, Set<String> reopened, List<String> out)
    {
        for (Party p : now)
        {
            if (prev.containsKey(p.getId()) || reopened.contains(p.getId())) continue;
            out.add(p.getHostRsn() + " created a party of " + p.getCapacity() + " for " + p.title()
                + " (" + PartyBoard.when(p.getScheduledFor()) + ").");
        }
    }

    // Guarded by `this`. Live again under the id of a formed row from the
    // last poll: the server re-opened it after a kick or a leave.
    private Set<String> reopened(Map<String, Party> now)
    {
        Set<String> out = new HashSet<>();
        for (String id : now.keySet())
        {
            if (!previous.containsKey(id) && previousFormedFrom.containsKey(id)) out.add(id);
        }
        return out;
    }

    // Guarded by `this`. Only the people who were in the formed party hear
    // about it; the player's own kick or leave was recorded before the write.
    private void reopenLines(Set<String> reopened, Map<String, Party> now, String rsn, List<String> out)
    {
        for (String id : reopened)
        {
            Party p = now.get(id);
            FormedParty f = previousFormedFrom.get(id);
            // It was full at its start, so "didn't fill" doesn't apply.
            if (p.isScheduled()) unfilled.add(id + "@" + p.getScheduledFor());
            if (!f.includes(rsn)) continue;
            List<String> gone = new ArrayList<>();
            for (FormedParty.Member m : f.getMembers())
            {
                Party.Applicant seated = p.seatFor(m.getRsn());
                if (!f.isHostedBy(m.getRsn()) && (seated == null || !seated.isAccepted())) gone.add(m.getRsn());
            }
            if (p.isHostedBy(rsn))
            {
                for (String name : gone)
                {
                    if (!kicked.remove(member(id, name))) out.add(name + " left your " + p.title() + " party; it's back on the board.");
                }
                continue;
            }
            Party.Applicant mine = p.applicantFor(rsn);
            if (mine == null || !mine.isAccepted())
            {
                // Not re-seated because they're in another ASAP party now: nothing to tell.
                if (!p.isScheduled() && inAsapParty(now, rsn)) continue;
                if (!selfLeft.remove(id)) out.add("You were removed from " + p.getHostRsn() + "'s " + p.title() + " party.");
            }
            else if (!gone.isEmpty())
            {
                out.add(p.getHostRsn() + "'s " + p.title() + " party is back on the board without " + String.join(", ", gone)
                    + ", looking for " + (p.getCapacity() - p.memberCount()) + " more.");
            }
        }
    }

    private static boolean inAsapParty(Map<String, Party> now, String rsn)
    {
        for (Party q : now.values())
        {
            Party.Applicant a = q.applicantFor(rsn);
            if (!q.isScheduled() && a != null && a.isAccepted()) return true;
        }
        return false;
    }

    private void diff(Map<String, Party> prev, Map<String, Party> now, String rsn, Map<String, FormedParty> formedFrom,
        Set<String> reopened, List<String> out)
    {
        for (Party p : now.values())
        {
            // Told by reopenLines instead (nobody was just accepted or added).
            if (reopened.contains(p.getId())) continue;
            Party before = prev.get(p.getId());
            if (p.isHostedBy(rsn))
            {
                hostLines(p, before, out);
                continue;
            }
            Party.Applicant mine = p.applicantFor(rsn);
            Party.Applicant mineBefore = before == null ? null : before.applicantFor(rsn);
            if (mine != null && mine.getStatus() != Party.Status.DECLINED && before != null
                && !Objects.equals(before.getScheduledFor(), p.getScheduledFor()))
            {
                out.add(p.getHostRsn() + " moved their " + p.title() + " party to " + PartyBoard.when(p.getScheduledFor()) + ".");
            }
            if (mine != null && mine.isAccepted() && (mineBefore == null || !mineBefore.isAccepted()))
            {
                out.add("You've been accepted to " + p.getHostRsn() + "'s "
                    + p.title() + " party" + world(p.getWorld()) + ".");
            }
            else if (mine != null && mineBefore != null && mine.getStatus() == Party.Status.DECLINED && mineBefore.getStatus() != Party.Status.DECLINED)
            {
                out.add(p.getHostRsn() + " declined your " + p.title() + " application.");
            }
            // Gone without leaving here: kicked, or they left on Discord. Only a
            // seated member is told; a pending application also disappears
            // quietly when the player joins another ASAP party.
            else if (mine == null && mineBefore != null && !selfLeft.remove(p.getId()) && mineBefore.isAccepted())
            {
                out.add("You're no longer in " + p.getHostRsn() + "'s " + p.title() + " party.");
            }
        }
        // Parties that vanished. Members of one that formed hear it from the
        // formed list; everyone else involved is told here.
        for (Party before : prev.values())
        {
            if (now.containsKey(before.getId())) continue;
            FormedParty formedAs = formedFrom.get(before.getId());
            boolean formed = formedAs != null;
            boolean expired = before.getExpiresAt() != null && !now().plus(EXPIRY_SLACK).isBefore(before.getExpiresAt());
            if (before.isHostedBy(rsn))
            {
                if (!formed && expired) out.add("Your " + before.title() + " post expired without filling.");
                continue;
            }
            Party.Applicant mineBefore = before.applicantFor(rsn);
            if (mineBefore == null || mineBefore.getStatus() == Party.Status.DECLINED || selfLeft.remove(before.getId())) continue;
            if (!formed)
            {
                out.add(expired ? before.getHostRsn() + "'s " + before.title() + " party expired."
                    : before.getHostRsn() + " disbanded their " + before.title() + " party.");
            }
            else if (!formedAs.includes(rsn))
            {
                out.add(before.getHostRsn() + "'s " + before.title() + " party filled without you.");
            }
        }
    }

    // The host's view: new applicants, and seated members who are gone
    // (they left, or the host kicked them on Discord).
    private void hostLines(Party p, Party before, List<String> out)
    {
        for (Party.Applicant a : p.pending())
        {
            // New, or back after leaving or being declined, or asking for another role.
            Party.Applicant was = before == null ? null : before.applicantFor(a.getRsn());
            if (was == null || !was.isPending() || was.getRole() != a.getRole())
            {
                out.add(a.getRsn() + " applied to your " + p.title() + " party"
                    + (a.getRole() == null ? "" : " as " + a.getRole().getDisplayName())
                    + (a.isLearner() ? " (learner)" : "") + ".");
            }
        }
        if (before == null) return;
        for (Party.Applicant a : before.accepted())
        {
            if (p.seatFor(a.getRsn()) == null && !kicked.remove(member(p.getId(), a.getRsn())))
            {
                out.add(a.getRsn() + " is no longer in your " + p.title() + " party.");
            }
        }
    }

    // Seated members of the player's own ASAP posts who drop out of clan
    // chat: reported once per absence, and only after being seen online
    // (a friend added by name may not be in the clan at all). They stay in
    // the party.
    private void offline(List<Party> now, String rsn, Set<String> online, List<String> out)
    {
        if (online.isEmpty()) return;
        Instant t = Instant.now();
        Set<String> current = new HashSet<>();
        for (Party p : now)
        {
            if (p.isScheduled() || !p.isHostedBy(rsn)) continue;
            for (Party.Applicant a : p.accepted())
            {
                String key = member(p.getId(), a.getRsn());
                current.add(key);
                if (online.contains(Names.player(a.getRsn())))
                {
                    seenOnline.add(key);
                    missingSince.remove(key);
                    reportedOffline.remove(key);
                }
                else if (seenOnline.contains(key))
                {
                    Instant since = missingSince.computeIfAbsent(key, k -> t);
                    if (Duration.between(since, t).compareTo(OFFLINE_GRACE) >= 0 && reportedOffline.add(key))
                    {
                        out.add(a.getRsn() + " went offline (your " + p.title() + " party).");
                    }
                }
            }
        }
        seenOnline.retainAll(current);
        missingSince.keySet().retainAll(current);
        reportedOffline.retainAll(current);
    }

    // Scheduled parties: "starts in N min" to the host and accepted
    // members, and one "didn't fill" to the host once the time passes.
    private void reminders(List<Party> now, Session session, List<String> out)
    {
        Instant t = now();
        Instant cutoff = t.plus(Duration.ofMinutes(15));
        startingSoon.values().removeIf(at -> !at.isAfter(t));
        for (Party p : now)
        {
            if (!p.isScheduled()) continue;
            boolean host = p.isHostedBy(session.getRsn());
            Party.Applicant mine = p.applicantFor(session.getRsn());
            boolean in = host || (mine != null && mine.isAccepted());
            Instant start = p.getScheduledFor();
            // Keyed by the start time too, so a moved party reminds again.
            String key = p.getId() + "@" + start;
            String reminder = session.getProfile() + "|" + key;
            if (in && start.isAfter(t) && !start.isAfter(cutoff) && !startingSoon.containsKey(reminder)
                && (config.lfgPartyNotifications() || config.lfgDesktopNotifications()))
            {
                whenLoggedIn(session, () -> remind(p, host, reminder));
            }
            // An already missed start on login is only a baseline.
            if (host && !start.isAfter(t) && !p.isFull() && unfilled.add(key) && primed)
            {
                out.add("Your " + p.title() + " party didn't fill by its start time. Edit the time or cancel it.");
            }
        }
    }

    // A logout can discard queued lines. Only count reminders ready for delivery
    // from the latest snapshot, so a reconnect can still show a missed one.
    private void remind(Party party, boolean host, String key)
    {
        boolean chat = config.lfgPartyNotifications();
        boolean desktop = config.lfgDesktopNotifications();
        Instant now = now();
        Instant start = party.getScheduledFor();
        if ((!chat && !desktop) || !start.isAfter(now)) return;
        synchronized (this)
        {
            if (previous.get(party.getId()) != party || startingSoon.putIfAbsent(key, start) != null) return;
        }
        long minutes = Duration.between(now, start).plusSeconds(59).toMinutes();
        String message = (host ? "Your " : party.getHostRsn() + "'s ") + party.title() + " party starts in "
            + Math.max(1, minutes) + " min" + world(party.getWorld()) + ".";
        if (chat) print(message);
        if (desktop) notifier.notify("Final Boss LFG: " + message);
    }

    // The server's clock: this computer's may be wrong.
    private Instant now()
    {
        return Instant.ofEpochMilli(clan.now());
    }

    private static String world(Integer world)
    {
        return world == null ? "" : " (World " + world + ")";
    }

    private void deliver(Session session, String message)
    {
        if (config.lfgPartyNotifications()) chat(session, message);
        if (config.lfgDesktopNotifications())
        {
            notifier.notify("Final Boss LFG: " + message);
        }
    }

    private void chat(Session session, String message)
    {
        whenLoggedIn(session, () -> print(message));
    }

    private void print(String message)
    {
        client.addChatMessage(ChatMessageType.GAMEMESSAGE, "", Chat.colored(config.chatColor(), "[LFG] " + message), null);
    }

    private void whenLoggedIn(Session session, Runnable action)
    {
        long captured = generation;
        clientThread.invokeLater(() -> {
            if (captured != generation || !clan.current(session)) return true;
            GameState state = client.getGameState();
            // Mid-teleport or hop: hold the line until the chatbox is back.
            if (state == GameState.LOADING || state == GameState.HOPPING || state == GameState.CONNECTION_LOST) return false;
            if (state == GameState.LOGGED_IN) action.run();
            return true;
        });
    }
}
