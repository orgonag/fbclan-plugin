package com.github.orgonag.fbclan.lfg;

import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Supabase;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import lombok.Builder;
import lombok.Value;

/**
 * A hosted party (one lfg_parties row) with its embedded applicants.
 * Immutable: the board rebuilds from each fetch. Membership is the host
 * plus accepted applicants.
 */
@Value
@Builder
public class Party
{
    public static final int MAX_DESCRIPTION = 120;
    public static final int MIN_CAPACITY = 2;
    public static final int MAX_CAPACITY = 100;
    public static final int MAX_INVOCATION = 600;
    // Scheduled starts may be up to 7 days after the post is created.
    public static final Duration SCHEDULE_WINDOW = Duration.ofHours(168);
    // An unfilled ASAP post leaves 12 h after creation (server rule,
    // migration 7); the server sends each post's `expires_at`.
    public static final Duration ASAP_LIFETIME = Duration.ofHours(12);
    // Per host: 1 ASAP post and up to this many scheduled ones.
    public static final int MAX_SCHEDULED = 7;

    public enum Status
    {
        PENDING, ACCEPTED, DECLINED;

        static Status fromKey(String key)
        {
            try
            {
                return key == null ? PENDING : valueOf(key.trim().toUpperCase());
            }
            catch (IllegalArgumentException e)
            {
                return PENDING;
            }
        }
    }

    // Where an applicant's kill count came from: their own client's
    // record, a hiscore lookup, or typed by hand.
    public enum KcSource
    {
        LOCAL, HISCORES, MANUAL;

        static KcSource fromKey(String key)
        {
            try
            {
                return key == null ? null : valueOf(key.trim().toUpperCase());
            }
            catch (IllegalArgumentException e)
            {
                return null;
            }
        }
    }

    /** One lfg_applicants row. */
    @Value
    public static class Applicant
    {
        String rsn;
        Role role;      // null for role-less activities
        boolean learner;
        Status status;
        Integer kc;     // null = unknown
        KcSource kcSource;
        boolean addedByHost;

        public boolean isAccepted()
        {
            return status == Status.ACCEPTED;
        }

        public boolean isPending()
        {
            return status == Status.PENDING;
        }

        // "Example", or "Example - M" for a name the host typed in.
        public String label()
        {
            return addedByHost ? rsn + " - M" : rsn;
        }

        static Applicant fromRow(JsonObject row)
        {
            String rsn = Names.untagged(Supabase.str(row, "rsn"));
            return rsn.isEmpty() ? null : new Applicant(rsn, Role.fromKey(Supabase.str(row, "role")),
                Supabase.bool(row, "learner"), Status.fromKey(Supabase.str(row, "status")), Supabase.intOrNull(row, "kc"),
                KcSource.fromKey(Supabase.str(row, "kc_source")), Supabase.bool(row, "added_by_host"));
        }
    }

    String id;          // null until created server-side
    long version;
    String hostRsn;
    Activity activity;
    boolean hardMode;
    int invocation;     // ToA only; 0 otherwise
    int capacity;
    String description;
    Integer world;
    int minKc;          // 0 = none
    LootRule lootRule;
    List<Role> requiredRoles;
    Role hostRole;
    boolean learner;
    boolean teacher;
    Instant createdAt;
    Instant scheduledFor;   // null = ASAP
    Instant expiresAt;      // server's; null for a local draft
    List<Applicant> applicants;

    // The template behind `!lfg tob 4`: every optional detail left at its
    // default, the host on "any role".
    public static Party quick(String hostRsn, Activity activity, boolean hard, int invocation, int capacity, Integer world)
    {
        boolean h = hard && activity.hasHardMode();
        return Party.builder()
            .hostRsn(hostRsn)
            .activity(activity)
            .hardMode(h)
            .invocation(activity.usesInvocation() ? invocation : 0)
            .capacity(capacity)
            .world(world)
            .lootRule(LootRule.SPLIT)
            .requiredRoles(Role.required(activity, h, capacity, Collections.emptyMap()))
            .hostRole(Role.any(activity, h))
            .createdAt(Instant.now())
            .applicants(Collections.emptyList())
            .build();
    }

    public String title()
    {
        return activity.partyTitle(hardMode, invocation);
    }

    public boolean isScheduled()
    {
        return scheduledFor != null;
    }

    // CM / HMT, or a ToA at expert-level invocation.
    public boolean isHard()
    {
        return hardMode || (activity.usesInvocation() && invocation >= 300);
    }

    public List<Applicant> accepted()
    {
        return applicants.stream().filter(Applicant::isAccepted).collect(Collectors.toList());
    }

    public List<Applicant> pending()
    {
        return applicants.stream().filter(Applicant::isPending).collect(Collectors.toList());
    }

    public int memberCount()
    {
        return 1 + (int) applicants.stream().filter(Applicant::isAccepted).count();
    }

    public boolean isFull()
    {
        return memberCount() >= capacity;
    }

    public boolean isHostedBy(String rsn)
    {
        return rsn != null && Names.same(hostRsn, rsn);
    }

    // That player's own row. A name the host typed in is only a seat on the
    // post and never the player's (server migration 12), so it is skipped.
    public Applicant applicantFor(String rsn)
    {
        Applicant a = seatFor(rsn);
        return a == null || a.isAddedByHost() ? null : a;
    }

    // Any row under that name, typed-in seats included.
    public Applicant seatFor(String rsn)
    {
        for (Applicant a : applicants)
        {
            if (rsn != null && Names.same(a.getRsn(), rsn))
            {
                return a;
            }
        }
        return null;
    }

    public List<Role> openRoles()
    {
        if (!activity.hasRoles())
        {
            return Collections.emptyList();
        }
        List<Role> taken = new ArrayList<>();
        taken.add(hostRole);
        for (Applicant a : accepted())
        {
            taken.add(a.getRole());
        }
        return Role.open(activity, requiredRoles, taken);
    }

    // What the party still needs: "Ranged, South freeze", or "3 of Melee,
    // Ranged, ..." while an "any role" member hasn't settled on a seat.
    public String needs()
    {
        List<Role> open = openRoles();
        int free = capacity - memberCount();
        return (free > 0 && open.size() > free ? free + " of " : "") + Role.summarize(open);
    }

    // Only reusable requirements belong in the character's saved setup.
    JsonObject setup()
    {
        JsonObject d = new JsonObject();
        d.addProperty("activity", activity.key());
        d.addProperty("hard_mode", hardMode);
        d.addProperty("invocation", invocation);
        d.addProperty("capacity", capacity);
        d.addProperty("min_kc", Math.max(0, minKc));
        d.addProperty("loot_rule", (lootRule == null ? LootRule.SPLIT : lootRule).name());
        d.addProperty("required_roles", Role.encode(requiredRoles));
        d.addProperty("host_role", hostRole == null ? null : hostRole.key());
        d.addProperty("learner", learner);
        d.addProperty("teacher", teacher);
        return d;
    }

    // The create/edit payload. The server owns id, host and timestamps.
    public JsonObject toJson()
    {
        JsonObject d = setup();
        d.addProperty("description", Names.sanitize(description, MAX_DESCRIPTION));
        d.addProperty("world", world);
        // Always sent (JSON null = ASAP) so an edit can switch back.
        d.addProperty("scheduled_for", scheduledFor == null ? null : scheduledFor.toString());
        return d;
    }

    static Party fromSetup(JsonObject row)
    {
        Activity activity = Activity.fromKey(Supabase.str(row, "activity"));
        int size = Supabase.intOr(row, "capacity", 0);
        if (activity == null || size < activity.minSize() || size > activity.getMaxPartySize()) return null;
        Party p = requirements(row, activity, size).applicants(Collections.emptyList()).build();
        return p.invocation <= MAX_INVOCATION && p.invocation >= 0 && p.minKc <= 100_000 && p.setup().equals(row) ? p : null;
    }

    // Tolerates missing optional columns; null when unusable.
    public static Party fromRow(JsonObject row)
    {
        Activity activity = Activity.fromKey(Supabase.str(row, "activity"));
        String host = Names.untagged(Supabase.str(row, "host_rsn"));
        if (activity == null || Supabase.str(row, "id").isEmpty() || host.isEmpty())
        {
            return null;
        }
        int capacity = Math.max(1, Supabase.intOr(row, "capacity", activity.getMaxPartySize()));
        // In the server's order: oldest application first.
        List<Applicant> applicants = new ArrayList<>();
        if (Supabase.has(row, "lfg_applicants") && row.get("lfg_applicants").isJsonArray())
        {
            for (JsonElement el : row.getAsJsonArray("lfg_applicants"))
            {
                Applicant a = el.isJsonObject() ? Applicant.fromRow(el.getAsJsonObject()) : null;
                if (a != null)
                {
                    applicants.add(a);
                }
            }
        }
        return requirements(row, activity, capacity)
            .id(Supabase.str(row, "id"))
            .version(Supabase.longOr(row, "version", 1))
            .hostRsn(host)
            // The server tags `description` with the start time for old
            // clients and sends the real text as `note`.
            .description(Supabase.has(row, "note") ? Supabase.str(row, "note") : null)
            .scheduledFor(Supabase.instant(row, "scheduled_for", null))
            .expiresAt(Supabase.instant(row, "expires_at", null))
            .world(Supabase.intOrNull(row, "world"))
            .createdAt(Supabase.instant(row, "created_at", Instant.now()))
            .applicants(Collections.unmodifiableList(applicants))
            .build();
    }

    private static PartyBuilder requirements(JsonObject row, Activity activity, int capacity)
    {
        return Party.builder()
            .activity(activity)
            .hardMode(Supabase.bool(row, "hard_mode"))
            .invocation(Supabase.intOr(row, "invocation", 0))
            .capacity(capacity)
            .minKc(Supabase.intOr(row, "min_kc", 0))
            .lootRule(LootRule.fromKey(Supabase.str(row, "loot_rule")))
            // ToB seats follow the size, as on the server; the stored string may
            // be an older plugin's layout.
            .requiredRoles(activity == Activity.TOB
                ? Role.tobComposition(capacity, Supabase.bool(row, "hard_mode"))
                : Role.decode(Supabase.str(row, "required_roles")))
            .hostRole(Role.fromKey(Supabase.str(row, "host_role")))
            .learner(Supabase.bool(row, "learner"))
            .teacher(Supabase.bool(row, "teacher"));
    }
}
