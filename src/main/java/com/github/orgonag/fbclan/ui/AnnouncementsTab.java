package com.github.orgonag.fbclan.ui;

import com.github.orgonag.fbclan.clan.ClanContent.Announcement;
import com.github.orgonag.fbclan.clan.ClanContent;
import com.github.orgonag.fbclan.core.Chat;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import javax.swing.JTextArea;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.ui.FontManager;

/** Clan announcements, full text, newest first. Plain text: nothing to inject. */
@Singleton
public class AnnouncementsTab extends Tab
{
    // Remember the visible content for the newest date, including same-day staff posts.
    // Its own group, kept apart from the plugin's settings.
    private static final String GROUP = "finalbossui";
    private static final String SEEN_KEY = "announcementSeen";

    private final ClanContent content;
    private final ConfigManager configManager;
    private String newest = "";
    private Runnable unreadListener = () -> {};

    @Inject
    public AnnouncementsTab(ClanContent content, ConfigManager configManager, @Named("finalboss") ScheduledExecutorService executor)
    {
        super("Announcements", executor);
        this.content = content;
        this.configManager = configManager;
    }

    // EDT. True when the latest day's published notices have changed.
    boolean unread()
    {
        return !newest.isEmpty() && !newest.equals(configManager.getConfiguration(GROUP, SEEN_KEY));
    }

    // EDT. The tab was opened.
    void markRead()
    {
        if (!unread()) return;
        configManager.setConfiguration(GROUP, SEEN_KEY, newest);
        unreadListener.run();
    }

    void setUnreadListener(Runnable listener)
    {
        unreadListener = listener;
    }

    @Override
    public void refresh()
    {
        load(content::announcements, this::render);
    }

    static String revision(List<Announcement> items)
    {
        if (items.isEmpty()) return "";
        Announcement first = items.get(0);
        // Preserve the marker used for a single post in the previous release.
        int hash = (first.getDate() + "|" + first.getTitle() + "|" + first.getBody()).hashCode();
        for (int i = 1; i < items.size() && first.getDate().equals(items.get(i).getDate()); i++)
            hash = 31 * hash + items.get(i).hashCode();
        return Integer.toHexString(hash);
    }

    private void render(List<Announcement> items)
    {
        newest = revision(items);
        if (isShowing()) markRead();
        else unreadListener.run();
        fill(() -> {
            if (items.isEmpty())
            {
                list.add(Theme.centered("No announcements yet."));
            }
            for (int i = 0; i < items.size(); i++)
            {
                Announcement a = items.get(i);
                // The clan's top entry (its own ordering) is outlined.
                Card card = Theme.card(i == 0 ? Theme.ACCENT : null);
                if (!a.getDate().isEmpty())
                {
                    card.add(Theme.text(a.getDate(), Theme.SUB));
                }
                if (!a.getTitle().isEmpty())
                {
                    JTextArea title = Theme.wrap(Chat.localTimes(a.getTitle()), Theme.ACCENT_HI);
                    title.setFont(FontManager.getRunescapeBoldFont());
                    card.add(title);
                }
                if (!a.getBody().isEmpty())
                {
                    JTextArea body = Theme.wrap(Chat.localTimes(a.getBody()), Theme.SOFT);
                    body.setFont(FontManager.getRunescapeFont());
                    card.add(body);
                }
                list.add(card);
            }
        });
    }
}
