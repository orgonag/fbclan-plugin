package com.github.orgonag.fbclan;

import com.github.orgonag.fbclan.clan.ClanContent;
import com.github.orgonag.fbclan.clan.KeywordOverlay;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.drops.DropLogger;
import com.github.orgonag.fbclan.drops.DropRates;
import com.github.orgonag.fbclan.lfg.BoardInfoBox;
import com.github.orgonag.fbclan.lfg.Killcounts;
import com.github.orgonag.fbclan.lfg.LfgCommand;
import com.github.orgonag.fbclan.lfg.PartyBoard;
import com.github.orgonag.fbclan.pbs.PersonalBests;
import com.github.orgonag.fbclan.progress.ProgressCollector;
import com.github.orgonag.fbclan.stats.CaBadges;
import com.github.orgonag.fbclan.stats.MemberStats;
import com.github.orgonag.fbclan.ui.Sidebar;
import com.google.inject.Provides;
import java.util.Collection;
import java.util.Collections;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import javax.swing.SwingUtilities;
import net.runelite.api.Client;
import net.runelite.api.Constants;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.PlayerChanged;
import net.runelite.api.events.StatChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.RuneScapeProfileChanged;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.NpcLootReceived;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.ui.overlay.infobox.InfoBoxManager;
import net.runelite.client.util.ExecutorServiceExceptionLogger;
import net.runelite.client.util.ImageUtil;
import net.runelite.http.api.loottracker.LootRecordType;

/**
 * Final Boss clan panel. Membership is checked against the daily roster
 * before uploads start. See {@link FinalBossConfig} for sharing settings.
 */
@PluginDescriptor(
    name = "Final Boss",
    description = "For Final Boss clan members: announcements, drop log, LFG, PB leaderboards and optional progress history",
    tags = {"clan", "final boss", "drops", "lfg", "looking for group", "leaderboard", "personal best",
        "pb", "announcements", "progress"}
)
public class FinalBossPlugin extends Plugin
{
    @Inject private Client client;
    @Inject private ClientThread clientThread;
    @Inject private ClientToolbar toolbar;
    @Inject private InfoBoxManager infoBoxes;
    @Inject private OverlayManager overlays;
    @Inject @Named("finalboss") private ScheduledExecutorService executor;
    @Inject private FinalBossConfig config;
    @Inject private Clan clan;
    @Inject private ClanContent content;
    @Inject private DropRates dropRates;
    @Inject private DropLogger drops;
    @Inject private PersonalBests pbs;
    @Inject private ProgressCollector progress;
    @Inject private MemberStats stats;
    @Inject private CaBadges badges;
    @Inject private PartyBoard parties;
    @Inject private Killcounts killcounts;
    @Inject private LfgCommand lfgCommand;
    // Swing: built in startUp (on the EDT), not at injection time.
    private Sidebar sidebar;

    private NavigationButton navButton;
    private BoardInfoBox boardInfoBox;
    private KeywordOverlay keyword;
    private ScheduledFuture<?> dropRefresh;
    private Future<?> upkeep;
    // Loot the Loot Tracker just reported, which the game may list as well.
    private Collection<ItemStack> chest = Collections.emptyList();
    private int chestTick;
    private int pickpocketTick;

    @Provides
    FinalBossConfig provideConfig(ConfigManager configManager)
    {
        return configManager.getConfig(FinalBossConfig.class);
    }

    // One thread of our own. RuneLite's is shared by every plugin, and a slow server would hold it for seconds.
    // Never shut down: these objects are reused when the plugin is switched back on, and an idle thread ends itself.
    @Provides
    @Singleton
    @Named("finalboss")
    ScheduledExecutorService worker()
    {
        ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "Final Boss");
            thread.setDaemon(true);
            return thread;
        });
        worker.setKeepAliveTime(1, TimeUnit.MINUTES);
        worker.allowCoreThreadTimeOut(true);
        worker.setRemoveOnCancelPolicy(true);
        return new ExecutorServiceExceptionLogger(worker);
    }

    @Override
    protected void startUp()
    {
        sidebar = injector.getInstance(Sidebar.class);
        // Locked until this session's membership check passes (a re-enable starts over).
        sidebar.showLoggedOut();
        clan.activate();
        clan.setListener(this::onStatus);
        // Once per client session: the welcome line and the CA icon list.
        content.resetSession();
        badges.reset();

        // Warm the item rules before the first loot event. Member content waits for login.
        executor.submit(content::refresh);

        navButton = NavigationButton.builder()
            .tooltip("Final Boss")
            .icon(ImageUtil.loadImageResource(getClass(), "icon.png"))
            .priority(10)
            .panel(sidebar)
            .build();
        toolbar.addNavigation(navButton);
        boardInfoBox = new BoardInfoBox(ImageUtil.loadImageResource(getClass(), "logo.png"), this, config, parties, clan);
        infoBoxes.addInfoBox(boardInfoBox);

        // Enabled mid-session: no LOGGED_IN event will fire.
        clientThread.invokeLater(() -> {
            if (client.getGameState() == GameState.LOGGED_IN) clan.verifyAfter(0);
        });
    }

    @Override
    protected void shutDown()
    {
        progress.reset();
        clan.deactivate();
        stopPolling();
        SwingUtilities.invokeLater(sidebar::closeWindows);
        toolbar.removeNavigation(navButton);
        infoBoxes.removeInfoBox(boardInfoBox);
    }

    private void onStatus(Clan.Status status)
    {
        Session session = clan.snapshot();
        if (status != Clan.Status.MEMBER && dropRefresh != null)
        {
            // A session can expire while the same character remains logged in.
            progress.reset();
            stopPolling();
            SwingUtilities.invokeLater(sidebar::closeWindows);
        }
        SwingUtilities.invokeLater(() -> {
            if (session == clan.snapshot()) sidebar.show(status);
        });
        // The ~700 KB drop-rate table, once per client session. A refused name never needs it.
        if (status != Clan.Status.VERIFYING && status != Clan.Status.NOT_MEMBER) executor.submit(dropRates::load);
        if (status != Clan.Status.MEMBER) return;
        parties.start();
        if (dropRefresh == null)
        {
            keyword = new KeywordOverlay(this, content, session);
            overlays.add(keyword);
            dropRefresh = executor.scheduleWithFixedDelay(() -> SwingUtilities.invokeLater(() -> {
                if (clan.current(session)) sidebar.refreshDropsIfVisible();
            }), 60, 60, TimeUnit.SECONDS);
        }
        loadBadges();
        executor.submit(content::refresh);
        // World-type and varp reads belong on the client thread.
        clientThread.invokeLater(() -> {
            if (!clan.current(session)) return;
            pbs.sync();
            stats.maybeSubmit();
            executor.submit(drops::flush);
        });
    }

    // CA icon tiers: once per client session, and only while the icons are on.
    private void loadBadges()
    {
        if (config.enableChatBadges()) executor.submit(badges::loadOnce);
    }

    private void stopParties()
    {
        parties.stop();
        SwingUtilities.invokeLater(sidebar::resetParties);
        killcounts.clear();
    }

    private void stopPolling()
    {
        stopParties();
        if (dropRefresh != null)
        {
            overlays.remove(keyword);
            keyword = null;
            dropRefresh.cancel(true);
            dropRefresh = null;
        }
    }

    // ------------------------------------------------------------ events

    @Subscribe
    public void onGameStateChanged(GameStateChanged event)
    {
        if (event.getGameState() == GameState.LOGGED_IN && !clan.isVerified())
        {
            // Let the login flow settle before reading the player name.
            clan.verifyAfter(3);
        }
        else if (event.getGameState() == GameState.LOGIN_SCREEN)
        {
            resetSession(false);
        }
    }

    @Subscribe
    public void onPlayerChanged(PlayerChanged event)
    {
        // A rename can keep the same RuneLite profile. Ignore ordinary appearance changes.
        Player player = event.getPlayer();
        if (player == null || player != client.getLocalPlayer()) return;
        String prior = clan.rsn();
        if (prior == null) return;
        String name = Names.normalize(player.getName());
        if (!name.isEmpty() && !name.equals(Names.normalize(prior)))
            resetSession(client.getGameState() == GameState.LOGGED_IN);
    }

    @Subscribe
    public void onRuneScapeProfileChanged(RuneScapeProfileChanged event)
    {
        resetSession(client.getGameState() == GameState.LOGGED_IN);
    }

    private void resetSession(boolean loggedIn)
    {
        progress.reset();
        clan.reset();
        stopPolling();
        SwingUtilities.invokeLater(() -> {
            sidebar.closeWindows();
            if (loggedIn) sidebar.show(Clan.Status.VERIFYING);
            else sidebar.showLoggedOut();
        });
        if (loggedIn) clan.verifyAfter(1);
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event)
    {
        if ("killcount".equals(event.getGroup()) || "personalbest".equals(event.getGroup()))
        {
            if (config.uploadProgress()) progress.onConfigChanged(event);
            return;
        }
        // Don't restart the whole plugin and lose half-filled party forms.
        if (!"finalboss".equals(event.getGroup())) return;
        if ("uploadProgress".equals(event.getKey()) && !config.uploadProgress())
        {
            progress.optOut();
        }
        else if ("enableChatBadges".equals(event.getKey()))
        {
            if (clan.isVerified()) loadBadges();
        }
        else if ("showKeyword".equals(event.getKey()) && config.showKeyword() && clan.isVerified())
        {
            executor.submit(content::refresh);
        }
        else if ("enableLfg".equals(event.getKey()))
        {
            clientThread.invokeLater(() -> {
                stopParties();
                if (clan.isVerified()) parties.start();
            });
        }
    }

    @Subscribe
    public void onItemContainerChanged(ItemContainerChanged event)
    {
        if (event.getContainerId() == InventoryID.INV)
        {
            drops.onInventoryChanged(event.getItemContainer());
        }
    }

    @Subscribe
    public void onStatChanged(StatChanged event)
    {
        if (config.uploadProgress()) progress.onStatChanged(event);
    }

    @Subscribe
    public void onGameTick(GameTick event)
    {
        drops.onTick();
        if (config.uploadProgress()) progress.onTick();
        // Retry waiting drop uploads about every 30 seconds. One job at a time, or a new drop waits behind them while the server hangs.
        if (client.getTickCount() % 50 == 0 && (upkeep == null || upkeep.isDone()))
        {
            // The content cache controls request intervals. Skip background refresh after five idle minutes.
            boolean active = clan.isVerified() && Math.min(client.getMouseIdleTicks(), client.getKeyboardIdleTicks())
                < TimeUnit.MINUTES.toMillis(5) / Constants.CLIENT_TICK_LENGTH;
            upkeep = executor.submit(() -> {
                drops.flush();
                if (active) content.refresh();
            });
        }
        // PBs and combat achievements every 30 minutes.
        if (client.getTickCount() % 3000 == 0)
        {
            pbs.sync();
            stats.maybeSubmit();
        }
    }

    // The game's own list of what this player got from an NPC, wherever it landed.
    @Subscribe
    public void onServerNpcLoot(ServerNpcLoot event)
    {
        // A Brimstone Chest is on it as well, under the slayer master's name.
        boolean seen = client.getTickCount() == chestTick && event.getItems().stream().anyMatch(chest::contains);
        if (!seen) onLoot(event.getComposition().getName(), event.getItems());
    }

    // The game sends no list while its own "Loot Tracker - Track loot" setting is off.
    @Subscribe
    public void onNpcLootReceived(NpcLootReceived event)
    {
        if (client.getVarbitValue(VarbitID.OPTION_LOOTTRACKER_DISABLED) == 1)
            onLoot(event.getNpc().getName(), event.getItems());
    }

    // Loot with no NPC behind it, such as raid chests and Barrows. Requires
    // the core Loot Tracker plugin (on by default).
    @Subscribe
    public void onLootReceived(LootReceived event)
    {
        if (event.getType() == LootRecordType.PICKPOCKET) pickpocketTick = client.getTickCount();
        if (event.getType() != LootRecordType.EVENT) return;
        chest = event.getItems();
        chestTick = client.getTickCount();
        onLoot(event.getName(), event.getItems());
    }

    private void onLoot(String name, Collection<ItemStack> items)
    {
        if (name == null) return;
        String source = Names.untagged(name);
        drops.onLoot(source, items);
        // Pickpockets come by the thousand and would crowd out the rest of the history.
        if (config.uploadProgress() && client.getTickCount() != pickpocketTick) progress.onLoot(source, items);
    }

    @Subscribe
    public void onChatMessage(ChatMessage event)
    {
        drops.onChatMessage(event);
        if (config.enableChatBadges())
        {
            badges.onChatMessage(event);
        }
        lfgCommand.onChatMessage(event);
        if (config.uploadProgress()) progress.onChatMessage(event);
    }
}
