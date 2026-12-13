# Final Boss Clan Plugin

An optional RuneLite side panel for the **Final Boss OSRS clan**. It makes it easier to find a group, share drops, see where you stand in the clan and catch announcements, all without leaving the game.

| | Feature | What it does |
|---|---|---|
| 1 | **LFG** | Post a party or apply to one. Posts stay up through logout and world hops. |
| 2 | **Drop log** | Big drops and pets are logged for the clan automatically. Screenshots are optional. |
| 3 | **PBs & leaderboards** | Clan rankings for XP, EHB, collection log, combat achievements, PBs and GP. |
| 4 | **Announcements** | Clan news in the panel, plus a one-line welcome in chat when you log in. |

Automatic clan uploads wait for membership confirmation. You can switch them off individually. Screenshots are off by default.

An illustrated version of this guide is at the [bottom of this page](#illustrated-guide).

## Getting started

1. In RuneLite open the **Plugin Hub** and search for **Final Boss**.
2. Install it and log in on your clan character.
3. Click the Final Boss icon in the RuneLite sidebar.
4. The panel unlocks automatically when your logged-in character matches the clan's daily verified **Wise Old Man roster**. New members and name changes may need to wait for the next update. Discord is optional.

If the check fails or you just joined the group, press **Retry** on the locked panel. Changing areas won’t repeat a failed check.

## 1. Looking for Group

Post a party or join one from inside RuneLite. Anyone who logs in later sees what is open and can apply.

**Host a party**

1. Open the **LFG** tab and press **Host a party**.
2. Check the activity and party size. The form remembers your last successful setup for this character, including roles and requirements. Each new post starts with the current world, a fresh time and empty notes.
3. Leave it on **ASAP**, or choose **Later** and set a start time up to 7 days ahead.
4. Press **Post now**. For roles, a minimum KC, the loot rule (Split by default, or FFA) or a description, press **Next (details)** first. Your own role starts as **Any**: you take whichever seat is left, so applicants can pick freely.

**Join a party**

1. Browse **Open parties** and filter by activity if you like.
2. Press **Apply**, choose your role and check your kill count before confirming. If the host changes the boss or difficulty, the form checks RuneLite’s records or the hiscores again.
3. You get a chat message when the host accepts you, with the world to hop to.

**Good to know**

- Posts survive logout and world hops. An ASAP post comes down when it fills, when the host cancels, or 12 hours after posting. A scheduled post that fills stays listed as full until its start time; one that doesn't fill comes down 3 hours after its start.
- Hosts can accept, decline or kick, and can add a member by name if a friend isn't using the plugin. A typed-in name only holds a seat, shows as "Name - M" and never affects the real player of that name; only the host can remove it. Applicants and hosts get a chat message for each of these.
- The host is told when a member leaves, and when a member of an ASAP party has been offline for a few minutes (they stay in the party). Members are told when they're kicked or the leader disbands the party.
- A host can run 1 ASAP post and up to 7 scheduled posts at once.
- Scheduled parties remind the host and accepted members 15 minutes before the start. Signing in during that window also gives you the reminder. The open and formed cards show the posted world when available. Cancelling a post asks for confirmation.
- When anyone posts a new party, you included, everyone gets a chat line such as "Example Host created a party of 4 for ToB (ASAP)". Turn it off with **Announce new parties in chat** (or with **Party chat notifications**, which silences every LFG chat line).
- While the board has posts, the clan logo appears in RuneLite's infobox row (where boss timers go) captioned ASAP/total, e.g. "2/6". Hover it for the breakdown by activity. It follows RuneLite's infobox size and position settings; turn it off with **Show party board infobox**.
- Filled parties show in a **Formed** list: ASAP ones for 3 hours, scheduled ones until 12 hours after their start.
- If someone drops out of a formed party, the host can **Kick** them from the Formed card, or they can **Leave party** themselves. The party goes back on the board with everyone else still in it, so the seat can be filled again. This works for 3 hours after an ASAP party fills, or until 3 hours after a scheduled party's start.
- Full parties stay on the board by default; switch on **Hide full** to see only parties with a free seat.
- From chat: `!lfg` lists open parties, `!lfg tob 4` posts an ASAP party with default settings, and `!lfg help` lists the activity names. Only you see the replies.
- Activities include all three raids plus **The Fractured Archive** (`!lfg tfa`), and **Clan Mass** for clan events (`!lfg mass`).

## 2. Drop log

A shared feed of the clan's notable loot. It is handy as a backup for clan events if nobody took a picture.

**What gets logged**

- **Valuable:** a single item worth 1,000,000 GP or more (GE price of one, not the stack, so rune and seed stacks don't count).
- **Rare:** a known drop rate of 1 in 250 or rarer, and worth at least 100,000 GP.
- **Pets**, with the pet's name when the client can tell which one it was.
- **Notable items** picked by clan staff, such as untradeable uniques.

Clue scrolls, long and curved bones, champion scrolls and keys are never logged by the value and rarity rules; the clan's notable list can override that. Items on the clan's **ignored** list (runes, seeds, bolts and the like) are never logged and never shown, whatever they are worth.

**Reading the feed**

- **All** shows the latest 50 eligible clan drops. **Mine** loads the latest 50 for your character. **Rare+** and **Pets** filter the clan list. Use **Find** to search the loaded entries by player, item or source.
- The count, GP and **Clan top** cover all eligible clan drops in the last 24 hours, even on busy days. Hover over the totals for exact figures.
- Click any drop for the date, UTC time and available screenshot. If staff remove a picture, the drop and its value stay in the log. Pet icons use the local game cache. For unnamed or duplicate pets, the log shows the sprite when the source identifies a single pet. A paw means the pet could not be identified.
- The panel reports pending and confirmed drops separately from screenshots. A local save failure means the plugin could not queue that drop. Keep your own evidence in that case.
- The feed refreshes every minute while the Drops tab is open.

**Screenshots and Discord**

**Screenshot Drops** is off by default. When enabled, it captures the whole client and may include RuneLite party member names. The plugin signs each screenshot and the drop IDs it belongs to. Drops in the same frame share one picture. Anyone with the link can view it.

If an image upload fails, the drop can still be logged. Screenshots over 8 MiB are skipped. You can also paste your own Discord webhook to post your drops to a channel.

Keep RuneLite's core **Loot Tracker** plugin enabled for raid and chest loot. A warning appears in the feed if it is inactive. Drops are queued on your computer and retried if the connection fails. Published capture rules refresh while you play.

To stop logging your drops, untick **Enable Drop Logging**. You can still read the clan feed.

## 3. PBs and leaderboards

Each Wise Old Man board shows its own last sync time when available. The clan refreshes these boards every six hours.

- **XP gained** and **EHB** this week, from Wise Old Man.
- **Collection log**: every member's count from the official OSRS hiscores, via Wise Old Man (nothing to upload).
- **Combat Achievements**.
- **Clan bests:** fastest boss and raid times, by team size.
- **GP this week:** total value of logged drops and the top contributors.

Click a card to search the board or choose a boss. Your row is highlighted and ties share a place. If a board fails to load, the plugin keeps its previous results. Reopen the tab after 30 seconds to retry.

Keep RuneLite’s **Chat Commands** plugin enabled so Final Boss can read your personal bests. After login and about every 30 minutes, Final Boss checks for new PBs and changes to your combat achievement totals. Slower times never replace faster ones. Both uploads skip special worlds such as Leagues and Deadman.

**Combat Achievement helmets**

Members with a high CA tier get a slayer helmet next to their name in chat:

| CA tier | Icon |
|---|---|
| Elite | Tztok slayer helmet |
| Master | Vampyric slayer helmet |
| Grandmaster | Tzkal slayer helmet |

## 4. Announcements

After membership is confirmed, the bell tab shows staff announcements, newest first. A red dot marks an unread post. The single login line shows a current clan headline or the usual welcome. Event times supplied as Discord timestamps display in your local time zone.

For a clan event, turn on **Show keyword**. When staff publish a keyword it appears above chat. Hold Alt to move or resize it. The overlay works with screenshots switched off. If you enable screenshots separately, they include the visible overlay. The keyword disappears when staff clear it and the plugin refreshes.

## Settings and defaults

RuneLite settings, search **Final Boss**, then the cog icon.

| Setting | Default |
|---|---|
| Chat message color (the plugin's own chat lines) | Purple |
| Show keyword | Off |
| Enable Drop Logging | On |
| Valuable drop threshold | 1,000,000 GP; cannot be set lower |
| Rare drop threshold | 1 in 250; cannot be set more common |
| Rare drop minimum value | 100,000 GP |
| Screenshot Drops | Off |
| Enable LFG | On |
| Party chat notifications | On |
| Party desktop notifications | Off |
| Announce new parties in chat | On |
| Kill count lookups | On |
| Show party board infobox | On |
| Discord Webhook URL | Blank (disabled) |
| Upload personal bests | On |
| Upload combat achievements | On |
| CA slayer helm chat icons | On |

## External services and privacy

The plugin uses the clan's **Supabase** backend for membership and shared features, RuneLite's **hiscore client** for optional kill count lookups, and **Discord** only when you supply a webhook.

- The plugin sends your character name and a temporary public key to FBClan. The server matches the name to a roster checked daily against Wise Old Man. The private key stays in memory. The plugin needs no passwords, game account hashes or Discord login.
- A short-lived session renews while you play. The server stores a session token hash, a public key fingerprint, a WOM player ID and expiry information. Logging out clears the local session. If membership cannot be checked, use Retry in the panel.
- The plugin signs each drop, PB batch, combat achievement update and party action with that login’s key. Automatic uploads can be switched off individually. An unconfirmed drop stays on this computer. After a name change, drops under the old name may stay queued.
- Depending on what is enabled, shared records include your RSN, logged drops, PB times, combat achievement totals, and your LFG posts and applications.
- Only enable screenshots if you want to share everything visible in your client. A screenshot can be attached only to recent drops confirmed under the same login.
- The Discord webhook URL stays in your local RuneLite configuration.

The roster confirms that a name belongs to a clan member. FBClan relies on the client to report the correct character, achievements and kill counts. A session cannot prove who controls a character.

## Building from source

Use **JDK 11 or newer**. The build targets Java 11.

```sh
./gradlew build
./gradlew run
```

On Windows, use `gradlew.bat`. The `run` task launches a RuneLite development client with the plugin loaded; the single class under `src/test` is that launcher. The plugin talks to the clan's backend, which is maintained separately.

## Credits

Item drop rates (`npc_drops.json`) are sourced from the
[OSRS Wiki](https://oldschool.runescape.wiki/) (licensed under
[CC BY-NC-SA 3.0](https://creativecommons.org/licenses/by-nc-sa/3.0/)),
parsed by [Flipping Utilities](https://github.com/Flipping-Utilities/parsed-osrs)
and transformed into the bundled format by the
[Dink](https://github.com/pajlads/DinkPlugin) plugin (BSD 2-Clause), whose
rarity lookup this plugin mirrors.

## License

BSD 2-Clause. See [LICENSE](LICENSE).

## Illustrated guide

![Final Boss plugin guide](docs/guide.png)
