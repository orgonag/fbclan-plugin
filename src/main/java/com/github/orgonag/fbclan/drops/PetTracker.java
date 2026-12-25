package com.github.orgonag.fbclan.drops;

import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.Value;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.events.ChatMessage;

/** Client-thread evidence for a local pet roll. A hint alone must never create a drop. */
final class PetTracker
{
    private static final int WAIT = 5;
    private static final Pattern BROADCAST = Pattern.compile(
        "^(?:\\[[^\\]]+\\] *)?([\\w -]{1,12}) (?:has a funny feeling like .{1,32} followed"
            + "|feels something weird sneaking into \\w+ backpack|feels like .{1,24} acquired something special)"
            + ": (.+?)(?: at [\\d,]+ .+)?\\.?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern KILL = Pattern.compile("^Your (.+?) kill count is: [\\d,]+\\.?$");

    private enum Kind { FOLLOWER, BACKPACK, DUPLICATE }
    private final Client client;
    private final DropRates rates;
    private final ArrayDeque<Hint> hints = new ArrayDeque<>();
    private long owner = -1; // The login these hints belong to. It survives a late sign-in.
    private Kind pending;
    private int tick;
    private Set<Integer> inventory;
    private Set<Integer> next = new HashSet<>();

    @Value
    private static class Hint
    {
        int tick;
        String source;
        int id;
        boolean backpack;
    }

    @Value
    static class Match
    {
        String source;
        String name;
        int id;
    }

    PetTracker(Client client, DropRates rates)
    {
        this.client = client;
        this.rates = rates;
    }

    void reset()
    {
        select(null);
    }

    private void select(Session session)
    {
        long login = session == null ? -1 : session.getGeneration();
        if (login == owner) return;
        owner = login;
        inventory = null;
        next.clear();
        pending = null;
        hints.clear();
    }

    private void hint(String source, int id, boolean backpack)
    {
        if (source == null && id <= 0) return;
        int now = client.getTickCount();
        while (!hints.isEmpty() && (hints.size() >= 12 || now - hints.peek().tick > WAIT + 2))
            hints.remove();
        hints.add(new Hint(now, source, id, backpack));
    }

    void loot(Session session, String source)
    {
        select(session);
        hint(source, 0, false);
    }

    void message(Session session, ChatMessage event)
    {
        ChatMessageType type = event.getType();
        boolean game = type == ChatMessageType.GAMEMESSAGE;
        boolean clan = type == ChatMessageType.CLAN_MESSAGE || type == ChatMessageType.CLAN_GIM_MESSAGE
            || type == ChatMessageType.CLAN_GUEST_MESSAGE;
        if (!game && !clan && type != ChatMessageType.SPAM) return;
        String line = Names.untagged(event.getMessage()).replace('\u00a0', ' ');
        select(session);
        if (game && DropRules.isPetMessage(line))
        {
            if (pending != null) return;
            tick = client.getTickCount();
            pending = DropRules.isDuplicatePet(line) ? Kind.DUPLICATE
                : DropRules.isFollowerPet(line) ? Kind.FOLLOWER : Kind.BACKPACK;
            return;
        }
        String label;
        if (clan)
        {
            Matcher m = BROADCAST.matcher(line);
            if (!m.matches() || !Names.same(m.group(1), session.getRsn())) return;
            label = m.group(2);
        }
        else if (line.startsWith("Untradeable drop: ") || line.startsWith("New item added to your collection log: "))
        {
            label = line.substring(line.indexOf(": ") + 2);
        }
        else
        {
            if (!line.startsWith("Your ")) return;
            Matcher m = KILL.matcher(line);
            if (m.matches())
            {
                String source = DropRules.displaySource(m.group(1));
                PetCatalog pets = rates.pets(client);
                if (pets != null && pets.bySource(source) > 0) loot(session, source);
            }
            return;
        }
        PetCatalog pets = rates.pets(client);
        if (pets != null) hint(null, pets.byName(label), false);
    }

    void inventory(Session session, ItemContainer bag)
    {
        select(session);
        PetCatalog pets = rates.pets(client);
        if (pets == null) return;
        next.clear();
        for (Item item : bag.getItems())
        {
            int id = item.getId();
            if (id > 0 && pets.name(id) != null && next.add(id)
                && inventory != null && !inventory.contains(id)) hint(null, id, true);
        }
        Set<Integer> previous = inventory;
        inventory = next;
        next = previous == null ? new HashSet<>() : previous;
    }

    boolean pending()
    {
        return pending != null;
    }

    private static int combine(int prior, int id)
    {
        if (id == 0 || id == prior) return prior;
        return prior == 0 ? id : -1;
    }

    Match settle(Session session)
    {
        select(session);
        if (pending == null || client.getTickCount() - tick < WAIT) return null;
        Kind kind = pending;
        pending = null;
        PetCatalog pets = rates.pets(client);
        int id = 0;
        String source = null;
        boolean multiple = false;
        for (Hint hint : hints)
        {
            int delta = hint.tick - tick;
            if (delta < -2 || delta > WAIT) continue;
            if (hint.source != null)
            {
                // A later unrelated kill is weaker evidence than an explicit pet name.
                if (delta > 2) continue;
                if (source != null && !source.equals(hint.source)) multiple = true;
                source = hint.source;
            }
            else if (!hint.backpack || kind == Kind.BACKPACK) id = combine(id, hint.id);
        }
        hints.clear();
        if (multiple) source = null;
        if (kind == Kind.FOLLOWER && pets != null)
        {
            NPC follower = client.getFollower();
            if (follower != null) id = combine(id, pets.byName(follower.getName()));
        }
        int inferred = pets == null || source == null ? 0 : pets.bySource(source);
        if (id == 0) id = inferred;
        else if (id != inferred) source = null;
        if (id < 0 || pets == null) id = 0;
        String name = kind == Kind.DUPLICATE ? "Pet (duplicate)" : "Pet";
        if (id > 0)
            name = "Pet (" + pets.name(id) + (kind == Kind.DUPLICATE ? " - duplicate)" : ")");
        return new Match(source == null ? "Pet drop" : source, name, id);
    }
}
