package com.github.orgonag.fbclan.ui;

import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Names;
import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.drops.DropRates;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import javax.inject.Singleton;
import javax.swing.ImageIcon;
import javax.swing.JLabel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import net.runelite.api.Client;
import net.runelite.api.EnumID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.game.ItemManager;

/** Resolve missing pet icons from the local game cache and bundled drop tables. */
@Singleton
final class DropIcons
{
    private final Client client;
    private final ClientThread clientThread;
    private final ItemManager items;
    private final Clan clan;
    private final DropRates rates;
    private volatile Pets pets; // Built once on the client thread.
    private static final ImageIcon PAW = paw();

    @Inject
    DropIcons(Client client, ClientThread clientThread, ItemManager items, Clan clan, DropRates rates)
    {
        this.client = client;
        this.clientThread = clientThread;
        this.items = items;
        this.clan = clan;
        this.rates = rates;
    }

    JLabel tile(DropLogTab.Drop drop, int size)
    {
        if (drop.id > 0) return Theme.tile(items, drop.id, drop.quantity, drop.tier(), size);
        JLabel icon = new JLabel(drop.pet() ? PAW : null, SwingConstants.CENTER);
        icon.setPreferredSize(new Dimension(size, size));
        if (!drop.pet()) return icon;
        if (pets != null) showPet(drop, icon);
        else
        {
            Session session = clan.snapshot();
            clientThread.invokeLater(() -> {
                if (!clan.current(session)) return;
                if (pets == null) pets = new Pets(client.getEnum(EnumID.PETS).getIntVals(), items);
                SwingUtilities.invokeLater(() -> {
                    if (clan.current(session)) showPet(drop, icon);
                });
            });
        }
        return icon;
    }

    private void showPet(DropLogTab.Drop drop, JLabel icon)
    {
        int itemId = drop.name.equals("Pet") || drop.name.equals("Pet (duplicate)")
            ? rates.petForSource(drop.npc, pets.ids)
            : pets.byName.getOrDefault(key(drop.name.substring(5, drop.name.length() - 1)), 0);
        if (itemId > 0) items.getImage(itemId).addTo(icon);
    }

    private static final class Pets
    {
        final Map<String, Integer> byName = new HashMap<>();
        final Set<Integer> ids = new HashSet<>();

        Pets(int[] values, ItemManager items)
        {
            for (int id : values)
            {
                if (id <= 0 || !ids.add(id)) continue;
                String key = key(items.getItemComposition(id).getMembersName());
                if (!key.isEmpty()) byName.merge(key, id, (a, b) -> 0);
            }
        }
    }

    private static String key(String name)
    {
        String key = Names.normalize(name);
        return key.startsWith("pet ") ? key.substring(4) : key;
    }

    private static ImageIcon paw()
    {
        BufferedImage image = new BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Theme.Tier.PET.edge);
        g.fillOval(5, 11, 14, 11);
        for (int i = 0; i < 4; i++) g.fillOval(1 + i * 6, i == 0 || i == 3 ? 6 : 1, 5, 7);
        g.dispose();
        return new ImageIcon(image);
    }
}
