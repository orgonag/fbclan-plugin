package com.github.orgonag.fbclan.drops;

import com.github.orgonag.fbclan.core.Session;
import com.github.orgonag.fbclan.core.Supabase;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/** Disk I/O only on workers. One atomic file per event; no credentials stored. */
public final class DropOutbox
{
    private final Path directory;
    public DropOutbox(Path directory) { this.directory = directory; }
    private Path eventFile(String id) { return directory.resolve(UUID.fromString(id) + ".json"); }

    public synchronized void add(Session session, JsonObject row) throws IOException
    {
        Files.createDirectories(directory);
        try (Stream<Path> files = Files.list(directory))
        {
            if (files.filter(p -> p.toString().endsWith(".json")).limit(1000).count() >= 1000)
                throw new IOException("Drop outbox is full (1000 events)");
        }
        JsonObject record = new JsonObject();
        record.addProperty("profile", session.getProfile());
        record.add("row", row);
        Path target = eventFile(Supabase.str(row, "event_id"));
        if (Files.exists(target)) throw new FileAlreadyExistsException("Drop already queued");
        Path temporary = Files.createTempFile(directory, "event-", ".tmp");
        try
        {
            Files.writeString(temporary, record.toString());
            try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temporary, target); }
        }
        finally { Files.deleteIfExists(temporary); }
    }
    public List<JsonObject> pending(Session session) throws IOException
    {
        return pending(session, true);
    }
    synchronized List<JsonObject> pending(Session session, boolean quarantine) throws IOException
    {
        List<JsonObject> out = new ArrayList<>();
        if (!Files.isDirectory(directory)) return out;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.json"))
        {
            for (Path file : files)
            {
                try
                {
                    JsonObject record = new JsonParser().parse(Files.readString(file)).getAsJsonObject();
                    // Matched on the RuneLite profile (the account), not the name: a
                    // drop saved before a rename still sends, under the name it was earned on.
                    // Older records name their endpoint; one from a dev build is left alone.
                    boolean live = !record.has("endpoint") || Supabase.PROJECT_URL.equals(Supabase.str(record, "endpoint"));
                    if (!live || !session.getProfile().equals(Supabase.str(record, "profile"))) continue;
                    JsonObject row = record.getAsJsonObject("row");
                    // A damaged record must never cause another event's file to be removed.
                    if (!file.equals(eventFile(Supabase.str(row, "event_id")))) throw new IllegalArgumentException();
                    out.add(row);
                }
                catch (CharacterCodingException | RuntimeException e)
                {
                    // Not a drop record: set it aside so it can't block the rest.
                    if (!quarantine) continue;
                    try { setAside(file, ".invalid"); }
                    catch (IOException ignored) { }
                }
                catch (IOException e)
                {
                    // Couldn't read it this time (locked?): leave it for the next retry.
                }
            }
        }
        return out;
    }
    public synchronized void reject(String id) throws IOException
    {
        setAside(eventFile(id), ".rejected");
    }
    private static void setAside(Path file, String suffix) throws IOException
    {
        try { Files.move(file, file.resolveSibling(file.getFileName() + suffix)); }
        catch (FileAlreadyExistsException e)
        {
            Files.move(file, file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + suffix));
        }
    }
    public synchronized void remove(String id) throws IOException
    {
        Files.deleteIfExists(eventFile(id));
    }
}
