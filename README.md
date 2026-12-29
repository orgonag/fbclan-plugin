# Final Boss Clan Plugin

An optional RuneLite side panel for the **Final Boss OSRS clan**. It makes it easier to find a group, share drops, see where you stand in the clan and catch announcements, all without leaving the game.

[Illustrated guide](#illustrated-guide) · [Getting started](#getting-started) · [Settings and defaults](#settings-and-defaults)

| Where | Feature | What it does |
|---|---|---|
| LFG tab | **[Looking for Group](#1-looking-for-group)** | Post a party or apply to one. Posts stay up through logout and world hops. |
| Drops tab | **[Drop log](#2-drop-log)** | Big drops and pets are logged for the clan automatically. Screenshots are optional. |
| PBs tab | **[PBs and leaderboards](#3-pbs-and-leaderboards)** | Clan rankings for XP, EHB, collection log, combat achievements, PBs and GP. |
| Bell tab | **[Announcements](#4-announcements)** | Clan news and one greeting per plugin session. |
| Settings | **[Progress history](#5-progress-history)** | Opt in to save your skill XP, boss kill counts and other supported progress over time. |

**What you share by default**

Once your clan membership is confirmed, Final Boss shares notable drops, personal bests, combat achievement points and your tier when available. The shared feeds and rankings are publicly readable. You can turn off each upload in settings. [Progress history](#5-progress-history) and screenshots are **off by default**.

**New in this update**

- Hosting a party is one window instead of three steps. The activity, size, start time, loot rule, requirements, roles and note are all there, with a preview of your card, and **Post party** posts it. The window opens as tall as the form where your screen has the room. Where it doesn't, scroll down for the rest.
- Changing the activity keeps what you set in that window: the start time, the note, the loot rule, and a party size, minimum KC or run type that still fits.
- When you host a party, a click in a number box selects the number, so what you type replaces it.
- The time picker shows each hour both ways, such as "8 PM · 20:00".
- Once a member is accepted, the form locks the activity, party size and roles while you edit, because those can no longer change.
- The party list and the announcements stay where you scrolled them when they refresh.
- The Fractured Archive has its own picture on party cards.

## Getting started

1. In RuneLite open the **Plugin Hub** and search for **Final Boss**.
2. Install it and log in on your clan character.
3. Click the Final Boss icon in the RuneLite sidebar.
4. The panel unlocks when your character matches the clan's **Wise Old Man** roster, which refreshes about every six hours. You don't need to link Discord or create a separate clan account.

If the clan server can't be reached, the panel keeps trying by itself and your new drops wait on your computer, without screenshots. If you just joined the group, press **Retry** after the next roster update.

**Changed your name?** Once Wise Old Man recognizes the new name under your existing player ID and the clan roster refreshes, your clan PBs, combat achievement points and saved progress follow you. Only current members appear on those rankings. If your name is missing, check the roster, then use **Retry** or log back in. The drop feed, weekly GP totals and parties still use the name recorded at the time. The **Mine** filter matches your current name, so older drops can be missing after a rename. Restart RuneLite to refresh cached combat achievement badges.

## 1. Looking for Group

Post a party or join one from inside RuneLite. Anyone who logs in later sees what is open and can apply.

**Host a party**

1. Open the **LFG** tab and press **Host a party**. Everything is in one window, with a preview of your card at the bottom. On a short screen, scroll down to reach it.
2. Check the activity and party size. The form remembers your last successful setup for this character, including roles and requirements. Each new post starts with the current world, a fresh time and an empty note.
3. Leave it on **ASAP**, or choose **Later** and set a start time up to 7 days ahead, in your computer's time zone.
4. Change what you need: the loot rule (Split by default, or FFA), a minimum KC, the run type, roles or a note. Your own role starts as **Any** (**Fill** in Chambers): you take whichever seat is left, so applicants can pick freely. In Barbarian Assault, choose your own role, because **Any** uses the one seat that is open to every role.
5. Press **Post party**. If the choices can't make a party, the preview says why.

Changing the activity keeps the start time, the note and a loot rule you picked. A party size you change in this window stays if the new activity allows it, and a minimum KC or run type stays where it still applies. Hard or challenge mode, the invocation and the roles start over. The loot rule, minimum KC and run type that came from your last setup belong to that activity: pick another and the ones you haven't touched go back to Split, any KC and Normal.

To change a post, press **Edit** on your card. Once a member is accepted, the activity, party size and roles are locked. The note, minimum KC, run type, start time and loot rule can still change.

**Join a party**

1. Browse **Open parties** and filter by activity if you like.
2. Press **Apply**, choose your role and check your kill count before confirming. If the host changes the boss or difficulty, the form checks RuneLite’s records or the hiscores again.
3. You get a chat message when the host accepts you, with the world to hop to.

**Good to know**

- Posts survive logout and world hops. An ASAP post comes down when it fills, when the host cancels, or 12 hours after posting. A scheduled post that fills stays listed as full until its start time; one that doesn't fill comes down 3 hours after its start.
- Hosts can accept, decline or kick, and can add a member by name if a friend isn't using the plugin. A typed-in name only holds a seat, shows as "Name - M" and never affects the real player of that name; only the host can remove it. Applicants get a chat message when they're accepted or declined, and hosts when someone applies.
- The host is told when someone is no longer in the party, and when a member of an ASAP party has been offline for a few minutes (they stay in the party). Members are told when they're no longer in it or the leader disbands it.
- A host can run 1 ASAP post and up to 7 scheduled posts at once. You can join one ASAP party at a time, and applying to another withdraws your earlier ASAP application.
- Scheduled parties remind the host and accepted members 15 minutes before the start. Signing in during that window also gives you the reminder. The open and formed cards show the posted world when available. Cancelling a post asks for confirmation.
- When anyone posts a new party, you included, everyone gets a chat line such as "Example Host created a party of 4 for TOB (ASAP)". Turn it off with **Announce new parties in chat** (or with **Party chat notifications**, which silences every LFG chat line).
- While the board has posts, the clan logo appears in RuneLite's infobox row (where boss timers go) captioned ASAP/total, e.g. "2/6". Hover it for the breakdown by activity. It follows RuneLite's infobox size and position settings; turn it off with **Show party board infobox**.
- Filled parties show in a **Formed** list: ASAP ones for 3 hours, scheduled ones until 12 hours after their start.
- If someone drops out of a formed party, the host can **Kick** them from the Formed card, or they can **Leave party** themselves. The party goes back on the board with everyone else still in it, so the seat can be filled again. This works for 3 hours after an ASAP party fills, or until 3 hours after a scheduled party's start.
- Full parties stay on the board by default; switch on **Hide full** to see only parties with a free seat.
- From chat: `!lfg` lists open parties, `!lfg tob 4` posts an ASAP party with default settings, and `!lfg help` lists the activity names. Only you see the replies.
- Activities include all three raids plus **The Fractured Archive** (`!lfg tfa`), and **Clan Mass** for clan events (`!lfg mass`).

## 2. Drop log

The feed shows notable clan loot, including supported drops from special worlds. If an event requires a screenshot, follow the event rules even when the drop appears here.

**What appears in the shared feed**

- **Valuable:** a single item worth 1,000,000 GP or more (GE price of one, not the stack, so rune and seed stacks don't count).
- **Rare drops** can qualify below 1M GP. By default, the odds must be 1 in 250 or rarer and the whole stack must be worth at least 100,000 GP.
- **Pets**, including duplicates. If the game gives too little information, the drop stays visible as **Pet unidentified**.
- **Notable items** picked by clan staff, such as untradeable uniques.

Clue scrolls, long and curved bones, champion scrolls and keys are excluded from the value and rarity rules. Staff can add them to the notable list. Items on the clan's **ignored** list stay out of the feed regardless of value. [Optional progress history](#5-progress-history) can include ordinary loot, including ignored items.

**Reading the feed**

- **All** shows the latest 50 eligible clan drops. **Mine** loads the latest 50 matching your current character name. Use **Find** to search the loaded entries by player, item or source.
- **Rare+** filters the clan list to pets, drops worth at least 10M GP and drops with odds of 1 in 100 or rarer. **Pets** shows pets only. The thresholds in your settings control what you submit. They don’t filter other players’ drops.
- The count, GP and **Clan top** cover all eligible clan drops in the last 24 hours, even on busy days. Drops from special worlds are listed too, but don't count in **GP this week**. Hover over the totals for exact figures.
- Click any drop for the date, UTC time and available screenshot. If staff remove a picture, the drop and its value stay in the log.
- The panel reports pending and confirmed drops separately from screenshots. A local save failure means the plugin could not queue that drop. Keep your own evidence in that case.
- The feed refreshes every minute while the Drops tab is open.

**How pets get their names**

Final Boss waits briefly after your own pet message. It checks game notices, clan announcements about your character, and new followers or backpack pets. A nearby boss kill or reward can also identify a pet if only one pet is possible. Matching happens on your computer. A clan announcement alone can’t log a pet.

A paw with **Pet unidentified** means there wasn’t a clear match. **Duplicate** stays visible even when the name is unknown. Older entries can show a name and icon if a saved item ID or source identifies the pet.

**Screenshots and Discord**

**Screenshot Drops** is off by default. When enabled, it captures the whole client and may include RuneLite party member names. The plugin signs each screenshot and the drop IDs it belongs to. Drops in the same frame share one picture. Anyone with the link can view it.

If an image upload fails, the drop can still be logged. A screenshot over 8 MiB is sent at half size. You can also paste your own Discord webhook to post your drops to a channel.

Keep RuneLite's core **Loot Tracker** plugin enabled for raid and chest loot. A warning appears in the feed if it is inactive. If a boss's drops never appear, turn on **Loot Tracker - Track loot** in the game's own settings, on mobile or the official client. Drops are queued on your computer and retried if the connection fails. Published capture rules refresh while you play.

To stop logging new drops in the feed and in progress history, untick **Enable Drop Logging**. You can still read the clan feed.

## 3. PBs and leaderboards

Each Wise Old Man board shows its own last sync time when available. The clan refreshes these boards every six hours.

- **XP gained** and **EHB** this week, from Wise Old Man.
- **Collection log** shows the top 20 counts from the official OSRS hiscores via Wise Old Man. No upload is required for this board.
- **Combat Achievements** shows the top 20 current members by uploaded points.
- **Clan bests** shows recent records and up to three fastest times per activity, split by team size where available.
- **GP this week** shows the value of drops logged on standard worlds, and the top contributors, over the last seven days.

Click a card to search the board or choose a boss. When you're listed, your row is highlighted. Equal results on the displayed list share a place. If a board fails to load, the plugin keeps its previous results. Reopen the tab after 30 seconds to retry.

Keep RuneLite’s **Chat Commands** plugin enabled so Final Boss can read your personal bests. With PB uploads on, each verified login sends your supported saved times to the clan board. Final Boss checks for changes to PBs and combat achievement totals about every 30 minutes. Slower times never replace faster ones. Both uploads skip special worlds such as Leagues and Deadman.

**Combat Achievement helmets**

Members with a high CA tier get a slayer helmet next to their name in chat:

| CA tier | Icon |
|---|---|
| Elite | Tztok slayer helmet |
| Master | Vampyric slayer helmet |
| Grandmaster | Tzkal slayer helmet |

## 4. Announcements

The bell tab shows staff announcements and clan events, newest first. The red dot marks changes to the latest day’s news when the list refreshes. Reopen the bell to see newly published posts. On the first verified login of a plugin session, chat shows one sentence with a current headline or the usual welcome. Event times supplied as Discord timestamps display in your local time zone.

For a clan event, turn on **Show keyword**. When staff publish a keyword it appears above chat. Hold Alt to move or resize it. The overlay works with screenshots switched off. If you enable screenshots separately, they include the visible overlay. Staff changes are checked every 30 minutes. While you’re active, the overlay checks for an updated or cleared keyword about every five minutes.

## 5. Progress history

Use **Final Boss → Leaderboards → Share progress history** to save progress in the clan's private database. The setting applies to every verified clan character using the same RuneLite settings profile. Each character’s history stays separate. All four tabs work with it off.

On a standard world, the plugin waits for membership confirmation and reads the current RuneLite character's available totals. It sends new or changed values on login or when you turn sharing on. During play it groups changes into roughly hourly uploads. An idle character with no changes sends no routine history updates. A short session can finish syncing the next time you log in on that profile.

| With history enabled | What the clan saves |
|---|---|
| Skill XP and boss counts | XP totals by skill and known positive boss or raid kill counts from **Chat Commands**. Counts are snapshots, so a change in a total doesn't give the exact time of every kill. |
| **Enable Drop Logging** on | Supported NPC, raid and chest loot, including ordinary items below the feed thresholds. Records include source, item ID, quantity and estimated unit price. Keep **Loot Tracker** enabled for chest rewards. |
| **Upload personal bests** on | Improvements over a previous time RuneLite has already saved. The regular PB board can also receive your first recorded time. |
| **Upload combat achievements** on | Combat achievement points and new combat tasks and collection log unlocks detected from supported game messages. |

The **Kill count lookups** switch applies to LFG. History reads counts already saved on this character without making extra hiscore requests.

Each observation has a time. Missing kill counts, silent unlocks and past loot can't be reconstructed from a login. The plugin doesn't send chat transcripts, screenshots, bank contents or inventory snapshots as part of progress history. The clan keeps the history for long-term statistics. Clan database administrators can access it. There is no history browser in the plugin.

**To pause sharing**, switch off **Share progress history**. This stops new history collection and uploads. Existing clan records stay saved. Unconfirmed changes can remain on this computer and resume when you turn sharing back on. Switching off a category also pauses history uploads that include that category. Your other clan settings still work independently.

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
| Share progress history | Off |

## External services and privacy

The plugin uses the clan's **Supabase** backend for membership and shared features, RuneLite's **hiscore client** for optional kill count lookups, and **Discord** for your drop messages, only when you supply a webhook.

- The plugin contacts the clan server when RuneLite starts, so the server sees your IP address. At each login it sends your character name and a temporary public key, also for characters outside the clan. The server matches the name to a roster that is checked against Wise Old Man about every six hours. The private key stays in memory. The plugin needs no passwords, game account hashes or Discord login.
- A short-lived session renews while you play. The server stores a session token hash, a public key fingerprint, a WOM player ID and expiry information. Logging out clears the local session. If membership can't be checked, the plugin tries again after 30 seconds, then less often, up to every 15 minutes.
- The plugin signs each drop, PB batch, combat achievement update, history batch and party action with that login’s key. An unconfirmed drop stays on this computer. If the server cannot verify a pre-rename drop, the plugin keeps its original name and waits for another verified login before retrying it.
- Progress history is tied to the verified Wise Old Man player ID. Pending history and the last values used to skip unchanged uploads are stored locally per RuneLite character in `finalboss-progress`. Temporary failures retry in the background. History uploads pause if the clan reaches its storage limit. Local storage is also limited, so long outages or closing the client abruptly can leave gaps.
- Depending on what is enabled, shared records include your RSN, logged drops, PB times, combat achievement totals, and your LFG posts and applications.
- Your parties also appear in the clan's Discord, with the names, roles, KC requirement, world, note and start time. Members who link their Discord account can apply, leave and manage parties there.
- The existing shared feeds and rankings have public read endpoints. Detailed progress history is private. Only enable screenshots if you want to share everything visible in your client. Anyone with the image link can view it.
- RuneLite stores your webhook URL in its settings. Final Boss sends drop notifications directly to Discord and keeps the URL out of the clan database.

The roster confirms that a name belongs to a clan member. FBClan relies on the client to report the correct character, achievements and kill counts. A session cannot prove who controls a character.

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

Explore the four tabs, event keyword and optional progress history with sample clan activity. Select the image to open the full-size guide.

[![Final Boss guide to setup, parties, drops, rankings, announcements, progress history and settings](docs/guide.png)](docs/guide.png)
