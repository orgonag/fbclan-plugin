package com.github.orgonag.fbclan.clan;

import com.github.orgonag.fbclan.FinalBossPlugin;
import com.github.orgonag.fbclan.core.Session;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.TitleComponent;

/** One native overlay, drawn into the game frame before normal captures. */
public final class KeywordOverlay extends OverlayPanel
{
    private final ClanContent content;
    private final Session session;
    private final TitleComponent title = TitleComponent.builder().color(Color.YELLOW).build();
    private String text;
    private int width;
    private Font font;

    public KeywordOverlay(FinalBossPlugin plugin, ClanContent content, Session session)
    {
        super(plugin);
        this.content = content;
        this.session = session;
        setPosition(OverlayPosition.ABOVE_CHATBOX_RIGHT);
        setLayer(OverlayLayer.ABOVE_WIDGETS);
        setMinimumSize(96);
        setClearChildren(false);
        panelComponent.getChildren().add(title);
    }

    @Override
    public String getName()
    {
        // RuneLite persists drag, snap and resize settings by overlay name.
        return "FinalBossKeyword_" + session.getProfile();
    }

    @Override
    public Dimension render(Graphics2D graphics)
    {
        String value = content.keyword(session);
        if (value.isEmpty()) return null;
        int preferred = getPreferredSize() == null ? 0 : getPreferredSize().width;
        if (!value.equals(text) || preferred != width)
        {
            width = preferred;
            text = value;
            title.setText(value);
            Font base = FontManager.getRunescapeBoldFont();
            int measured = graphics.getFontMetrics(base).stringWidth(value);
            int natural = Math.max(129, measured + 12);
            panelComponent.setPreferredSize(new Dimension(natural, 0));
            int available = (width > 0 ? width : natural) - 12;
            float scale = Math.min(3f, (float) available / Math.max(90, measured));
            font = base.deriveFont(base.getSize2D() * scale);
            // Pixel rounding can widen a long word as the panel is resized.
            while (font.getSize2D() > 3 && graphics.getFontMetrics(font).stringWidth(value) > available)
                font = font.deriveFont(font.getSize2D() - 0.5f);
        }
        Font previous = graphics.getFont();
        graphics.setFont(font);
        try { return super.render(graphics); }
        finally { graphics.setFont(previous); }
    }
}
