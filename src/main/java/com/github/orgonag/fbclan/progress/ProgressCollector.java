package com.github.orgonag.fbclan.progress;

import com.github.orgonag.fbclan.FinalBossConfig;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.drops.DropRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Skill;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.StatChanged;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import net.runelite.client.hiscore.HiscoreSkill;
import net.runelite.client.hiscore.HiscoreSkillType;
import net.runelite.client.util.Text;

/** Opt-in, client-thread observations. Only immutable copies cross into the disk/upload queue. */
@Singleton
public class ProgressCollector
{
    private static final EnumSet<Skill> SKILLS = EnumSet.range(Skill.ATTACK, Skill.SAILING);
    private static final Pattern UNLOCK = Pattern.compile(
        "(New item added to your collection log|Congratulations, you've completed an? "
        + "(?:easy|medium|hard|elite|master|grandmaster) combat task): (?:@[a-z0-9_]+@)?(.+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LABEL = Pattern.compile("[a-zA-Z0-9 '\"()\\[\\],.\\-:!/?&+%_]{1,120}");
    private static final Pattern UNSAFE = Pattern.compile("(?i)//|\\]\\(|__|\\b(?:https?|ftp|data|javascript|mailto):"
        + "|www\\.|[a-z0-9]\\.[a-z]{2,}\\b|\\d+\\.\\d+\\.\\d+\\.\\d+");
    private static final Map<String, String> BOSSES = new HashMap<>();
    static
    {
        // Chat Commands stores other counters (including laps). Use the local boss list, no lookup.
        for (HiscoreSkill skill : HiscoreSkill.values())
        {
            if (skill.getType() != HiscoreSkillType.BOSS) continue;
            String key = Names.normalize(skill.getName()).replace(":", "");
            BOSSES.put(key, key);
            if (key.startsWith("the ")) BOSSES.put(key.substring(4), key);
        }
        BOSSES.put("the nightmare", "nightmare");
        BOSSES.put("barrows chest", "barrows chests");
        BOSSES.put("lunar chest", "lunar chests");
        BOSSES.put("theatre of blood entry mode", "theatre of blood entry mode");
        BOSSES.put("tombs of amascut entry mode", "tombs of amascut entry mode");
    }

    private final Client client;
    private final FinalBossConfig config;
    private final Clan clan;
    private final ConfigManager profiles;
    private final ItemManager items;
    private final ProgressQueue queue;
    private final Map<Skill, Integer> xp = new EnumMap<>(Skill.class);
    private final Map<String, Integer> counts = new HashMap<>();
    private Session owner;
    private boolean xpChanged;
    private int points;

    @Inject
    public ProgressCollector(Client client, FinalBossConfig config, Clan clan, ConfigManager profiles,
                             ItemManager items, ProgressQueue queue)
    {
        this.client = client;
        this.config = config;
        this.clan = clan;
        this.profiles = profiles;
        this.items = items;
        this.queue = queue;
    }

    private boolean active(Session session)
    {
        return config.uploadProgress() && clan.current(session) && session.getProfile().equals(profiles.getRSProfileKey())
            && client.getGameState() == GameState.LOGGED_IN && clan.onStandardWorld()
            && client.getLocalPlayer() != null && Names.same(session.getRsn(), client.getLocalPlayer().getName());
    }

    private JsonObject event(String type)
    {
        JsonObject row = new JsonObject();
        row.addProperty("type", type);
        row.addProperty("at", clan.now());
        return row;
    }

    // The server refuses a whole batch if one label in it could be more than plain text.
    static boolean valid(String value)
    {
        return value.equals(value.trim()) && LABEL.matcher(value).matches()
            && value.chars().anyMatch(Character::isLetterOrDigit) && !UNSAFE.matcher(value).find();
    }

    // One settled baseline per verified session. Then use the existing 50-tick retry cadence.
    public synchronized void onTick()
    {
        Session session = clan.snapshot();
        boolean first = owner != session;
        if ((!first && client.getTickCount() % 50 != 0) || !active(session)) return;
        if (first)
        {
            if (client.getSkillExperience(Skill.HITPOINTS) <= 0) return;
            clear();
            owner = session;
            for (Skill skill : SKILLS) observeXp(skill, client.getSkillExperience(skill));
            for (String key : profiles.getRSProfileConfigurationKeys("killcount", session.getProfile(), ""))
            {
                observeKc(key, profiles.getConfiguration("killcount", session.getProfile(), key));
            }
        }
        if (config.enableStatsUpload())
        {
            int current = client.getVarbitValue(VarbitID.CA_POINTS);
            if (current > 0 && current <= 10000 && current != points)
            {
                JsonObject row = event("ca");
                row.addProperty("points", current);
                queue.record(session, row);
                points = current;
            }
        }
        flush();
        // Include this login's observations in the first check. The journal skips unchanged values.
        queue.check(session);
    }

    public synchronized void onStatChanged(StatChanged change)
    {
        if (owner != null && SKILLS.contains(change.getSkill()) && active(owner))
            observeXp(change.getSkill(), change.getXp());
    }

    private void observeXp(Skill skill, int value)
    {
        if (value < 0 || value > 200_000_000) return;
        Integer prior = xp.get(skill);
        if (prior != null && value <= prior) return;
        xp.put(skill, value);
        xpChanged = true;
    }

    private void observeKc(String key, String value)
    {
        String boss = BOSSES.get(Names.normalize(key).replace(":", ""));
        if (boss == null) return;
        try
        {
            int count = Integer.parseInt(value);
            if (count > 0) counts.merge(boss, count, Math::max);
        }
        catch (NumberFormatException ignored) { } // Missing or malformed local entry.
    }

    public synchronized void onConfigChanged(ConfigChanged change)
    {
        // Chat Commands writes synchronously on the client thread. Ignore remote config refreshes.
        if (!client.isClientThread() || owner == null || !owner.getProfile().equals(change.getProfile())
            || !active(owner) || change.getNewValue() == null) return;
        if ("killcount".equals(change.getGroup()))
        {
            observeKc(change.getKey(), change.getNewValue());
            return;
        }
        if (!"personalbest".equals(change.getGroup()) || !config.enablePbUpload() || change.getOldValue() == null) return;
        String boss = Names.normalize(change.getKey());
        if (!valid(boss)) return;
        try
        {
            long ms = Math.round(Double.parseDouble(change.getNewValue()) * 1000);
            long prior = Math.round(Double.parseDouble(change.getOldValue()) * 1000);
            if (ms < 10 || ms >= prior || prior >= 86_400_000) return;
            JsonObject row = event("pb");
            row.addProperty("boss", boss);
            row.addProperty("ms", ms);
            queue.record(owner, row);
        }
        catch (NumberFormatException ignored) { }
    }

    public void onChatMessage(ChatMessage message)
    {
        if (message.getType() != ChatMessageType.GAMEMESSAGE && message.getType() != ChatMessageType.SPAM) return;
        Session session = clan.snapshot();
        if (!config.enableStatsUpload() || !active(session)) return;
        Matcher match = UNLOCK.matcher(Text.removeTags(message.getMessage()));
        if (!match.matches()) return;
        String label = match.group(2).trim();
        if (!valid(label)) return;
        boolean collection = match.group(1).equalsIgnoreCase("New item added to your collection log");
        JsonObject row = event(collection ? "collection" : "task");
        row.addProperty(collection ? "item" : "task", label);
        queue.record(session, row);
    }

    public void onLoot(String source, Collection<ItemStack> stacks)
    {
        Session session = clan.snapshot();
        if (!config.enableDropLogging() || !active(session)) return;
        String name = Names.untagged(DropRules.displaySource(source));
        if (!valid(name)) return;
        JsonArray lines = new JsonArray();
        for (ItemStack stack : stacks)
        {
            if (stack.getId() <= 0 || stack.getQuantity() <= 0) continue;
            JsonArray line = new JsonArray();
            line.add(stack.getId());
            line.add(stack.getQuantity());
            line.add(Math.max(0, Math.min(Integer.MAX_VALUE, items.getItemPrice(stack.getId()))));
            lines.add(line);
            if (lines.size() == 128)
            {
                loot(session, name, lines);
                lines = new JsonArray();
            }
        }
        if (lines.size() > 0) loot(session, name, lines);
    }

    private void loot(Session session, String source, JsonArray lines)
    {
        JsonObject row = event("loot");
        row.addProperty("source", source);
        row.add("items", lines);
        queue.record(session, row);
    }

    private void flush()
    {
        if (xpChanged)
        {
            JsonObject row = event("xp");
            JsonObject values = new JsonObject();
            xp.forEach((skill, value) -> values.addProperty(skill.name(), value));
            row.add("values", values);
            queue.record(owner, row);
            xpChanged = false;
        }
        counts.forEach((boss, count) -> {
            JsonObject row = event("kc");
            row.addProperty("boss", boss);
            row.addProperty("count", count);
            queue.record(owner, row);
        });
        counts.clear();
    }

    // Shutdown may be on the EDT. Finish only already verified observations, never read game state.
    public synchronized void reset()
    {
        if (owner != null && clan.current(owner) && config.uploadProgress()) flush();
        clear();
        queue.reset();
    }

    public synchronized void optOut()
    {
        clear();
        queue.optOut();
    }

    private void clear()
    {
        owner = null;
        xp.clear();
        xpChanged = false;
        counts.clear();
        points = 0;
    }
}
