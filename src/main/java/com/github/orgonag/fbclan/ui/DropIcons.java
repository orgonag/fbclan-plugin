package com.github.orgonag.fbclan.ui;

import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.drops.DropRates;
import com.github.orgonag.fbclan.drops.PetCatalog;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import javax.inject.Inject;
import javax.inject.Singleton;
import javax.swing.ImageIcon;
import javax.swing.JLabel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import net.runelite.api.Client;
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
    private PetCatalog pets; // EDT reference to the shared cache.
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

    // Resolve the whole page before filtering so Find also matches inferred names.
    void prepare(List<DropLogTab.Drop> rows, Runnable redraw)
    {
        if (rows.stream().noneMatch(DropLogTab.Drop::needsPetLookup)) return;
        if (pets != null)
        {
            rows.forEach(d -> d.resolve(pets));
            return;
        }
        Session session = clan.snapshot();
        clientThread.invokeLater(() -> {
            if (!clan.current(session)) return;
            PetCatalog catalog = rates.pets(client);
            if (catalog == null) return;
            SwingUtilities.invokeLater(() -> {
                if (!clan.current(session)) return;
                pets = catalog;
                rows.forEach(d -> d.resolve(pets));
                redraw.run();
            });
        });
    }

    JLabel tile(DropLogTab.Drop drop, int size)
    {
        if (drop.id > 0) return Theme.tile(items, drop.id, drop.quantity, drop.tier(), size);
        JLabel icon = new JLabel(drop.pet() ? PAW : null, SwingConstants.CENTER);
        icon.setPreferredSize(new Dimension(size, size));
        if (drop.sprite > 0) items.getImage(drop.sprite).addTo(icon);
        return icon;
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
