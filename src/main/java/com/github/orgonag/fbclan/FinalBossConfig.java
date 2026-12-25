package com.github.orgonag.fbclan;

import com.github.orgonag.fbclan.core.Chat;
import com.github.orgonag.fbclan.drops.DropRules;
import java.awt.Color;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;

// Key names are stable across versions so members' settings survive.
@ConfigGroup("finalboss")
public interface FinalBossConfig extends Config
{
    @ConfigSection(name = "Drop Logging", description = "Settings for drop logging", position = 0)
    String dropLoggingSection = "dropLogging";

    @ConfigSection(name = "Looking For Group", description = "Settings for the LFG party board", position = 1)
    String lfgSection = "lfg";

    @ConfigSection(name = "Discord Integration", description = "Settings for Discord webhook", position = 2)
    String discordSection = "discord";

    @ConfigSection(name = "Leaderboards", description = "Clan leaderboards settings", position = 3)
    String leaderboardsSection = "leaderboards";

    @ConfigItem(
        keyName = "chatColor",
        name = "Chat message color",
        description = "Color of the plugin's chat lines: the welcome message, LFG notifications and !lfg replies",
        position = -2
    )
    default Color chatColor()
    {
        return Chat.DEFAULT;
    }

    @ConfigItem(
        keyName = "showKeyword",
        name = "Show keyword",
        description = "Show the current clan event keyword above chat. Hold Alt to move or resize it.",
        position = -1
    )
    default boolean showKeyword()
    {
        return false;
    }

    // ------------------------------------------------------------ drops

    @ConfigItem(
        keyName = "enableDropLogging",
        name = "Enable Drop Logging",
        description = "Log notable drops for the clan. With Share progress history on, also save ordinary NPC "
            + "and chest loot in private history. Disable to stop both.",
        section = dropLoggingSection,
        position = 0
    )
    default boolean enableDropLogging()
    {
        return true;
    }

    @Range(min = DropRules.MIN_THRESHOLD_GP)
    @ConfigItem(
        keyName = "dropThresholdGp",
        name = "Valuable drop threshold (GP)",
        description = "Any single item worth at least this much (GE price of one, not the stack) is logged, rare or not — 1m minimum",
        section = dropLoggingSection,
        position = 1
    )
    default int dropThresholdGp()
    {
        return DropRules.MIN_THRESHOLD_GP;
    }

    @Range(min = DropRules.MIN_RARE_DENOMINATOR, max = 1_000_000)
    @ConfigItem(
        keyName = "rareDropThreshold",
        name = "Rare drop threshold (1 in X)",
        description = "Log drops whose drop rate is 1 in X or rarer, even below the valuable threshold. "
            + "250 = 1 in 250 or rarer (the minimum). Uses the OSRS Wiki drop table; "
            + "drops it doesn't cover only qualify by value or the clan's notable list.",
        section = dropLoggingSection,
        position = 2
    )
    default int rareDropThreshold()
    {
        return DropRules.MIN_RARE_DENOMINATOR;
    }

    @Range(min = 0)
    @ConfigItem(
        keyName = "rareDropMinValueGp",
        name = "Rare drop min value (GP)",
        description = "A rare drop must also be worth at least this much to be logged, so rare junk "
            + "stays out. Set to 0 to log every rare drop regardless of value (untradeables included).",
        section = dropLoggingSection,
        position = 3
    )
    default int rareDropMinValueGp()
    {
        return 100_000;
    }

    @ConfigItem(
        keyName = "enableDropScreenshots",
        name = "Screenshot Drops",
        description = "Save a picture of your whole client with each drop you log. Stored publicly: anyone with the link can view it.",
        section = dropLoggingSection,
        position = 4
    )
    default boolean enableDropScreenshots()
    {
        return false;
    }

    // ------------------------------------------------------------ lfg

    @ConfigItem(
        keyName = "enableLfg",
        name = "Enable LFG",
        description = "Enable the Looking For Group party board and the !lfg chat command",
        section = lfgSection,
        position = 0
    )
    default boolean enableLfg()
    {
        return true;
    }

    @ConfigItem(
        keyName = "lfgPartyNotifications",
        name = "Party chat notifications",
        description = "Post LFG party events to your chatbox: applicants to your party, "
            + "your application being accepted or declined, and parties you're in forming or being disbanded",
        section = lfgSection,
        position = 1
    )
    default boolean lfgPartyNotifications()
    {
        return true;
    }

    @ConfigItem(
        keyName = "lfgDesktopNotifications",
        name = "Party desktop notifications",
        description = "Also send a desktop notification for LFG party events (uses RuneLite's notification settings)",
        section = lfgSection,
        position = 2
    )
    default boolean lfgDesktopNotifications()
    {
        return false;
    }

    @ConfigItem(
        keyName = "lfgNewPostAnnouncements",
        name = "Announce new parties in chat",
        description = "Post a chat line whenever anyone (you included) creates a party, e.g. "
            + "\"Example Host created a party of 4 for TOB (ASAP)\". Needs Party chat notifications on.",
        section = lfgSection,
        position = 3
    )
    default boolean lfgNewPostAnnouncements()
    {
        return true;
    }

    @ConfigItem(
        keyName = "lfgKcLookups",
        name = "Kill count lookups",
        description = "Look up kill counts on the public OSRS hiscores when an applicant's client didn't "
            + "send one, and to prefill your own on the apply form",
        section = lfgSection,
        position = 4
    )
    default boolean lfgKcLookups()
    {
        return true;
    }

    @ConfigItem(
        keyName = "lfgInfoBox",
        name = "Show party board infobox",
        description = "While the board has posts, show the clan logo in RuneLite's infobox row captioned "
            + "ASAP/total; hover it for the breakdown. Size and position follow RuneLite's infobox settings.",
        section = lfgSection,
        position = 5
    )
    default boolean lfgInfoBox()
    {
        return true;
    }

    // ------------------------------------------------------------ discord

    @ConfigItem(
        keyName = "discordWebhookUrl",
        name = "Discord Webhook URL",
        description = "Discord webhook URL for drop notifications (leave empty to disable)",
        section = discordSection,
        position = 0
    )
    default String discordWebhookUrl()
    {
        return "";
    }

    // ------------------------------------------------------------ leaderboards

    @ConfigItem(
        keyName = "enablePbUpload",
        name = "Upload personal bests",
        description = "Send your boss personal-best times (RSN, boss name, time) to the clan's leaderboard database. "
            + "On by default — disable to opt out. Skipped on Leagues/Deadman/speedrun worlds.",
        section = leaderboardsSection,
        position = 0
    )
    default boolean enablePbUpload()
    {
        return true;
    }

    @ConfigItem(
        keyName = "enableStatsUpload",
        name = "Upload combat achievements",
        description = "Send your RSN, combat achievement points and tier when available "
            + "to the clan's dashboard. On by default — disable to opt out. "
            + "With progress history enabled, this also controls combat task and collection log unlocks. "
            + "Skipped on Leagues/Deadman/speedrun worlds.",
        section = leaderboardsSection,
        position = 1
    )
    default boolean enableStatsUpload()
    {
        return true;
    }

    @ConfigItem(
        keyName = "enableChatBadges",
        name = "CA slayer helm chat icons",
        description = "Show the Tztok/Vampyric/Tzkal slayer helmet next to clan members' names in chat "
            + "for Elite/Master/Grandmaster combat achievement tiers",
        section = leaderboardsSection,
        position = 2
    )
    default boolean enableChatBadges()
    {
        return true;
    }

    @ConfigItem(
        keyName = "uploadProgress",
        name = "Share progress history",
        description = "Save XP and boss counts for verified clan characters on this settings profile. "
            + "Private clan history syncs on login and about hourly when changed. "
            + "Includes ordinary loot, PB improvements, combat tasks and collection unlocks when their uploads "
            + "are enabled. Standard worlds only. Unsent history stays on this computer until sharing resumes.",
        section = leaderboardsSection,
        position = 3
    )
    default boolean uploadProgress()
    {
        return false;
    }
}
