package com.github.orgonag.fbclan.core;

import java.awt.Color;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.regex.Pattern;
import net.runelite.client.util.ColorUtil;

/**
 * The plugin's one chat colour: every line it prints (welcome, LFG
 * notifications, !lfg replies) uses the "Chat message color" setting
 * (purple by default) so players can tell it apart from game messages.
 * Remote text inside must already be tag-free.
 */
public final class Chat
{
    public static final Color DEFAULT = new Color(0xA020F0);
    // Published timestamps remain readable on older clients. Never guess at prose like "tomorrow".
    private static final Pattern TIMESTAMP = Pattern.compile(
        "<t:(\\d{9,10})(?::[tTdDfFR])?>|\\b(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}(?::\\d{2})?) UTC\\b");
    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm[:ss]", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("MMM d, uuuu HH:mm z", Locale.ENGLISH);

    private static final DateTimeFormatter PRECISE = DateTimeFormatter.ofPattern("MMM d, uuuu HH:mm:ss z", Locale.ENGLISH);

    private Chat()
    {
    }

    public static String localTimes(String text)
    {
        return TIMESTAMP.matcher(text).replaceAll(m -> {
            try
            {
                Instant at = m.group(1) == null
                    ? LocalDateTime.parse(m.group(2), UTC).toInstant(ZoneOffset.UTC)
                    : Instant.ofEpochSecond(Long.parseLong(m.group(1)));
                return (at.getEpochSecond() % 60 == 0 ? LOCAL : PRECISE).format(at.atZone(ZoneId.systemDefault()));
            }
            catch (DateTimeException invalid)
            {
                return m.group();
            }
        });
    }

    public static String colored(Color color, String line)
    {
        return ColorUtil.wrapWithColorTag(line, color == null ? DEFAULT : color);
    }
}
