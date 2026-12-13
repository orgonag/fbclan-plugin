package com.github.orgonag.fbclan.drops;

import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Session;
import java.util.StringJoiner;

/** This login's receipts. The disk queue remains the source of truth after a restart. */
public final class DropStatus
{
    enum Result { QUEUED, CONFIRMED, CONFLICT, UNSAVED, PHOTO_OK, PHOTO_FAILED }

    private final Clan clan;
    private Session owner;
    private int pending, confirmed, failed, conflicts;
    private String photo = "";
    private Runnable listener = () -> {};

    DropStatus(Clan clan) { this.clan = clan; }

    public synchronized void onChange(Runnable listener) { this.listener = listener; }

    private boolean active(Session session)
    {
        if (!clan.current(session)) return false;
        if (session != owner)
        {
            owner = session;
            pending = confirmed = failed = conflicts = 0;
            photo = "";
        }
        return true;
    }

    synchronized void pending(Session session, int count)
    {
        if (!active(session) || pending == count) return;
        pending = count;
        listener.run();
    }

    synchronized void record(Session session, Result result)
    {
        if (!active(session)) return;
        switch (result)
        {
            case QUEUED: pending++; break;
            case CONFIRMED: pending--; confirmed++; break;
            case CONFLICT: pending--; conflicts++; break;
            case UNSAVED: failed++; break;
            case PHOTO_OK: photo = "Last screenshot saved"; break;
            case PHOTO_FAILED: photo = "Last screenshot unconfirmed"; break;
        }
        listener.run();
    }

    public synchronized String text(boolean logging)
    {
        if (!clan.current(owner)) return "";
        StringJoiner lines = new StringJoiner("\n");
        StringJoiner counts = new StringJoiner(" · ");
        if (confirmed > 0) counts.add(confirmed + " confirmed");
        if (pending > 0) counts.add(pending + (logging ? " pending" : " paused"));
        if (counts.length() > 0) lines.add("You · " + counts);
        if (failed > 0) lines.add("Local save failed for " + failed + (failed == 1 ? " drop." : " drops."));
        if (conflicts > 0) lines.add(conflicts + " saved for review");
        if (!photo.isEmpty()) lines.add(photo);
        return lines.toString();
    }
}
