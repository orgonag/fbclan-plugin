package com.github.orgonag.fbclan.lfg;

import com.github.orgonag.fbclan.core.ApiResult;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.core.Supabase;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.config.ConfigManager;

/**
 * The fb_board / fb_lfg API (protocol 3). Each write takes the session it
 * acts for and returns null when done, else a known local error
 * or "" when there is no specific reason. Each logical
 * write has one retry identity.
 */
@Singleton
@Slf4j
public class PartyApi
{
    @Value public static class Snapshot { List<Party> parties; List<FormedParty> formed; }
    private static final String LAST_SETUP = "lastPartySetup";
    private final Supabase db;
    private final Clan clan;
    private final ConfigManager config;

    @Inject
    public PartyApi(Supabase db, Clan clan, ConfigManager config)
    {
        this.db = db;
        this.clan = clan;
        this.config = config;
    }

    // Executor. Null when the board can't be read or parsed.
    public Snapshot fetch()
    {
        JsonObject body = db.board().payload();
        if (body == null || Supabase.intOr(body, "protocol", 0) != 3) return null;
        List<Party> parties = new ArrayList<>();
        List<FormedParty> formed = new ArrayList<>();
        try
        {
            for (JsonElement el : body.getAsJsonArray("parties"))
            {
                // A row this version can't read (a newer activity) is skipped, not fatal.
                Party p = Party.fromRow(el.getAsJsonObject());
                if (p != null) parties.add(p);
            }
            for (JsonElement el : body.getAsJsonArray("formed"))
            {
                FormedParty f = FormedParty.fromRow(el.getAsJsonObject());
                if (f != null) formed.add(f);
            }
        }
        catch (RuntimeException e) { return null; }
        return new Snapshot(Collections.unmodifiableList(parties), Collections.unmodifiableList(formed));
    }

    public Party lastSetup(Session s)
    {
        if (!clan.current(s)) return null;
        try
        {
            String json = config.getConfiguration("finalboss", s.getProfile(), LAST_SETUP);
            return json == null ? null : Party.fromSetup(new JsonParser().parse(json).getAsJsonObject());
        }
        catch (RuntimeException ignored) { return null; }
    }

    public String save(Session s, Party party)
    {
        if (!party.isHostedBy(s.getRsn())) return "";
        JsonObject d = party.toJson();
        if (party.getId() != null) d.addProperty("id", party.getId());
        String failure = command(s, party.getId() == null ? "create" : "edit", d, party.getId() == null ? null : party.getVersion());
        if (failure == null)
        {
            // A preference failure must never turn a confirmed post into a retry.
            try
            {
                clan.ifCurrent(s, () -> config.setConfiguration("finalboss", s.getProfile(), LAST_SETUP, party.setup().toString()));
            }
            catch (RuntimeException ignored) { log.warn("Could not remember party settings"); }
        }
        return failure;
    }

    public String disband(Session s, String id)
    {
        return command(s, "disband", data(id), null);
    }

    public String apply(Session s, String id, Role role, boolean learner, Integer kc, Party.KcSource source)
    {
        JsonObject d = data(id);
        d.addProperty("role", role == null ? null : role.key());
        d.addProperty("learner", learner);
        d.addProperty("kc", kc);
        d.addProperty("kc_source", source == null ? null : source.name());
        return command(s, "apply", d, null);
    }

    // The player leaving a party, or withdrawing/dismissing an application.
    public String leave(Session s, String id)
    {
        return command(s, "leave", target(id, s.getRsn()), null);
    }

    // The host removing someone.
    public String kick(Session s, String id, String rsn)
    {
        return command(s, "kick", target(id, rsn), null);
    }

    public String setStatus(Session s, String id, String rsn, Party.Status status)
    {
        return command(s, status == Party.Status.ACCEPTED ? "accept" : "decline", target(id, rsn), null);
    }

    // `party` as last loaded. Someone who already applied is accepted instead
    // (the server would refuse a second row for them with a database error).
    public String addMember(Session s, Party party, String rsn, Role role)
    {
        Party.Applicant existing = party.seatFor(rsn);
        if (existing != null && existing.isAccepted()) return "They're already in this party.";
        if (existing != null)
        {
            // Pending, or declined but perhaps re-applied since the last refresh.
            String accepted = setStatus(s, party.getId(), rsn, Party.Status.ACCEPTED);
            return !existing.isPending() && "Application changed or removed".equals(accepted)
                ? "You declined them earlier. Ask them to apply again." : accepted;
        }
        JsonObject d = target(party.getId(), rsn);
        d.addProperty("role", role == null ? null : role.key());
        return command(s, "add", d, null);
    }

    public String deleteFormed(Session s, String id)
    {
        return command(s, "remove_formed", data(id), null);
    }

    // A formed party losing a member goes back on the board (server re-opens it).
    public String leaveFormed(Session s, String formedId)
    {
        return command(s, "leave_formed", data(formedId), null);
    }

    public String kickFormed(Session s, String formedId, String rsn)
    {
        return command(s, "kick_formed", target(formedId, rsn), null);
    }

    // ------------------------------------------------------------ plumbing

    private static JsonObject data(String id)
    {
        JsonObject d = new JsonObject();
        d.addProperty("id", id);
        return d;
    }

    private static JsonObject target(String id, String rsn)
    {
        JsonObject d = data(id);
        d.addProperty("rsn", rsn);
        return d;
    }

    // Only an edit carries the party's version (so it can't overwrite a
    // newer one). Everything else is re-checked by the server under its
    // lock; a version there would refuse the action whenever anyone else
    // touched the party since the last poll.
    private String command(Session session, String action, JsonObject data, Long expected)
    {
        if (!clan.current(session)) return "";
        JsonObject args = new JsonObject();
        args.addProperty("p_action", action);
        args.addProperty("p_actor", session.getRsn());
        args.add("p_data", data);
        args.addProperty("p_operation", UUID.randomUUID().toString());
        if (expected != null) args.addProperty("p_expected", expected);
        for (int attempt = 0; attempt < 2 && clan.current(session); attempt++)
        {
            ApiResult result = clan.write(session, "fb_lfg", args);
            if (result.acknowledged()) return null;
            if (!result.retryable() || result.getHttpStatus() == 429) return failure(result);
        }
        return "";
    }

    private static String failure(ApiResult result)
    {
        JsonObject reply = result.object();
        if (reply == null) return "";
        switch (Supabase.str(reply, "reason"))
        {
            case "application_changed": return "Application changed or removed";
            case "already_applied": return "They have just applied. Accept them from the list above.";
            case "party_full": return "Party is full.";
            case "party_missing": return "This party is no longer available.";
            case "party_changed": return "This party changed. Check the board and try again.";
            default:
                if (result.getHttpStatus() == 409) return "This party changed. Check the board and try again.";
                if (result.getHttpStatus() == 404 && "not_found".equals(Supabase.str(reply, "status")))
                    return "This party is no longer available.";
                return Supabase.str(reply, "refusal"); // The party rules' own sentence, never a database error.
        }
    }
}
