package com.github.orgonag.fbclan.progress;

import com.github.orgonag.fbclan.FinalBossConfig;
import com.github.orgonag.fbclan.core.ApiResult;
import com.github.orgonag.fbclan.core.Clan;
import com.github.orgonag.fbclan.core.Session;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.RuneLite;

/** A single ordered worker handles disk and network activity. No game reads on that worker. */
@Singleton
@Slf4j
public class ProgressQueue
{
    private final Clan clan;
    private final FinalBossConfig config;
    private final ScheduledExecutorService executor;
    private final Path directory;
    private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);
    private Session owner;
    private List<JsonObject> incoming = new ArrayList<>();
    private boolean scheduled;

    // Worker only. Never let a profile switch relabel queued data.
    private long nextCheck;
    private Session checked;
    private int failures;
    private long retryAt;

    @Inject
    public ProgressQueue(Clan clan, FinalBossConfig config, @Named("finalboss") ScheduledExecutorService executor)
    {
        this(clan, config, executor, RuneLite.RUNELITE_DIR.toPath().resolve("finalboss-progress"));
    }

    ProgressQueue(Clan clan, FinalBossConfig config, ScheduledExecutorService executor, Path directory)
    {
        this.clan = clan;
        this.config = config;
        this.executor = executor;
        this.directory = directory;
    }

    public synchronized void record(Session session, JsonObject event)
    {
        if (!config.uploadProgress() || !clan.current(session)) return;
        select(session);
        incoming.add(event);
        if (incoming.size() >= 64) drain(false);
        if (!scheduled)
        {
            scheduled = true;
            executor.schedule(this::checkpoint, 5, TimeUnit.SECONDS);
        }
    }

    private synchronized void checkpoint()
    {
        scheduled = false;
        drain(false);
    }

    public synchronized void check(Session session)
    {
        if (!config.uploadProgress() || !clan.current(session)) return;
        select(session);
        drain(true);
    }

    private void select(Session session)
    {
        if (session == owner) return;
        drain(false);
        owner = session;
    }

    public synchronized void reset()
    {
        drain(false);
        owner = null;
    }

    public synchronized void optOut()
    {
        // Stop requests. Already saved changes stay on the same profile until sharing resumes.
        incoming.clear();
        owner = null;
        tail = tail.thenRunAsync(() -> checked = null, executor);
    }

    private void drain(boolean send)
    {
        Session session = owner;
        if (session == null || (!send && incoming.isEmpty())) return;
        List<JsonObject> edits = incoming;
        incoming = new ArrayList<>();
        enqueue(session, edits, send, 0);
    }

    private synchronized void enqueue(Session session, List<JsonObject> edits, boolean send, int attempt)
    {
        tail = tail.handleAsync((ignored, error) -> {
            try
            {
                if (config.uploadProgress()) process(session, edits, send);
            }
            catch (IOException | RuntimeException e)
            {
                // Retry a failed local checkpoint separately. A saved request already has a durable UUID.
                if (!edits.isEmpty() && attempt < 3 && config.uploadProgress())
                    executor.schedule(() -> enqueue(session, edits, false, attempt + 1), 30, TimeUnit.SECONDS);
                log.warn("Final Boss could not save or sync progress ({})", e.getClass().getSimpleName());
            }
            return null;
        }, executor);
    }

    private void process(Session session, List<JsonObject> edits, boolean send) throws IOException
    {
        boolean login = checked != session;
        long now = clan.now();
        if (edits.isEmpty() && !login && (now < nextCheck || now < retryAt)) return;

        // Another client may have advanced this profile since the preceding checkpoint.
        Files.createDirectories(directory);
        Path lock = directory.resolve(ProgressJournal.key(session.getProfile()) + ".lock");
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock())
        {
            ProgressJournal journal = new ProgressJournal(directory, session.getProfile());
            boolean full = false;
            for (JsonObject event : edits)
                if (!journal.add(event)) full = true;
            journal.save();
            edits.clear();
            if (full) log.warn("Final Boss progress buffer full. Some new observations were skipped.");
            if (!clan.current(session)) return;
            nextCheck = journal.nextCheck(now);
            if (!send) return;
            if (checked != null && !checked.getProfile().equals(session.getProfile()))
            {
                retryAt = 0;
                failures = 0;
            }
            checked = session;
            if (!journal.hasWork() || now < retryAt) return;
            JsonObject batch = journal.prepare(now, login, config);
            if (batch == null)
            {
                nextCheck = Math.max(journal.nextCheck(now), now + 30_000L);
                return;
            }
            nextCheck = now;
            if (!ProgressJournal.allowed(batch, config) || !clan.current(session)) return;
            ApiResult result = clan.write(session, "fb_submit_progress", batch);
            int status = result.getHttpStatus();
            if (status == 409 || status == 413 || status == 422)
            {
                journal.reject();
                log.warn("Final Boss kept a rejected progress batch locally (HTTP {})", status);
            }
            else if (!journal.confirm(result))
            {
                // A timeout can occur after commit. Retry the same UUID with a fresh proof.
                retryAt = now + Math.min(900_000L, 60_000L << Math.min(failures++, 4));
                return;
            }
            nextCheck = journal.nextCheck(now);
            retryAt = 0;
            failures = 0;
        }
    }
}
