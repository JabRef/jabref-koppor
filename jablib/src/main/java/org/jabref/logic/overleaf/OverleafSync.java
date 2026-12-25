package org.jabref.logic.overleaf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import org.jabref.logic.exporter.AtomicFileOutputStream;
import org.jabref.logic.exporter.FileChangedException;
import org.jabref.logic.l10n.Localization;
import org.jabref.logic.util.io.FileSnapshot;
import org.jabref.model.util.FileUpdateListener;
import org.jabref.model.util.FileUpdateMonitor;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/// Keeps a library file and a BibTeX file of an Overleaf project the same while both are edited.
///
/// Each round is a three-way merge by lines ([TextMerge]) of the file and the Overleaf document, with the text both
/// held after the previous round as their common ancestor. What the merge adds to the document is sent as an
/// operational-transformation update, what it adds to the file is written to the file.
///
/// Usage: [#connect], [#join], [#start], and finally [#close].
@NullMarked
public class OverleafSync implements FileUpdateListener, AutoCloseable {

    /// Which side to take when file and document differ at the start, where there is no common ancestor yet
    public enum Start {
        USE_OVERLEAF,
        USE_LIBRARY,
        /// For a document that was the same as the library when it was joined: what changed since is merged
        MERGE
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(OverleafSync.class);
    private static final int TIMEOUT_SECONDS = 30;
    private static final int FILE_QUIET_MILLIS = 500;
    /// A collaborator in the middle of typing leaves entries half-written, which the library should not get to see.
    /// ponytail: a pause of this length within an unfinished entry still lets it through.
    private static final int COLLABORATOR_QUIET_MILLIS = 3000;
    private static final int MAX_ROUNDS = 5;
    private static final int MAX_RECONNECTS = 5;
    private static final int RECONNECT_DELAY_SECONDS = 10;

    private record Remote(String content, int version) {
    }

    private final OverleafClient client;
    private final OverleafProject project;
    private final Path file;
    private final Charset charset;
    private final FileUpdateMonitor fileMonitor;
    private final Consumer<String> onStopped;
    /// One thread for everything that changes file or document, so that rounds and reconnects never overlap
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("JabRef Overleaf synchronization").factory());

    private volatile @Nullable OverleafSocket socket;
    private volatile @Nullable OverleafDocument document;
    private volatile @Nullable CompletableFuture<Void> ownUpdateApplied;
    private @Nullable ScheduledFuture<?> scheduledRound;
    /// Identifies the socket whose events count
    private volatile @Nullable Object connection;
    private volatile boolean remoteChanged;
    /// `System.nanoTime()` until which a collaborator is taken to be typing
    private volatile long collaboratorQuietUntil = System.nanoTime();
    private volatile boolean stopped;
    /// Before [#start], nothing may be merged: which side to take is still open
    private volatile boolean started;
    private volatile boolean reconnecting;

    /// The text file and document both held after the last round. Only used on the executor's thread once started.
    private String synced = "";
    private String lineSeparator = "\n";

    /// @param charset   the encoding of the library file
    /// @param onStopped called with the reason if the synchronization gives up; not called on [#close]
    public OverleafSync(OverleafClient client, OverleafProject project, Path file, Charset charset, FileUpdateMonitor fileMonitor, Consumer<String> onStopped) {
        this.client = client;
        this.project = project;
        this.file = file;
        this.charset = charset;
        this.fileMonitor = fileMonitor;
        this.onStopped = onStopped;
    }

    /// @return the BibTeX files of the project, one of which is to be passed to [#join]
    public List<OverleafDocument> connect() throws IOException {
        OverleafSocket opened = open();
        socket = opened;
        return OverleafDocument.bibliographiesOf(opened.awaitProject());
    }

    /// Events of a socket that has been replaced meanwhile are dropped: they would be taken for those of its successor
    private OverleafSocket open() throws IOException {
        Object opened = new Object();
        connection = opened;
        return client.open(project, (name, arguments) -> {
            if (connection == opened) {
                onEvent(name, arguments);
            }
        });
    }

    /// @return whether the document differs from the library file, in which case [#start] needs to know which to take
    public boolean join(OverleafDocument document) throws IOException {
        this.document = document;
        synced = fetch().content();
        return !synced.equals(readFile());
    }

    public void start(Start start) throws IOException {
        if (start != Start.MERGE) {
            // The user took time to choose; the choice applies to the document as it is now.
            // With USE_LIBRARY, the document is the ancestor, which makes the whole difference a change of the file.
            synced = fetch().content();
        }
        if (start == Start.USE_OVERLEAF && !synced.equals(readFile())) {
            // No snapshot to check against: the user just chose to replace the content of the file
            writeFile(synced, null);
        }
        started = true;
        fileMonitor.addListenerForFile(file, this);
        scheduleRound(FILE_QUIET_MILLIS);
    }

    @Override
    public void fileUpdated() {
        scheduleRound(FILE_QUIET_MILLIS);
    }

    /// Several events in a row (a save writes more than once, a collaborator types) are handled by a single round,
    /// which starts once no further event has arrived for the given time.
    private synchronized void scheduleRound(int quietMillis) {
        if (stopped || !started) {
            return;
        }
        ScheduledFuture<?> pending = scheduledRound;
        if (pending != null) {
            pending.cancel(false);
        }
        // A save must not cut the wait for a collaborator short
        long delayMillis = Math.max(quietMillis, TimeUnit.NANOSECONDS.toMillis(collaboratorQuietUntil - System.nanoTime()));
        scheduledRound = executor.schedule(() -> {
            try {
                synchronize();
            } catch (IOException | RuntimeException e) {
                OverleafSocket current = socket;
                if (current != null && current.isClosed() && !stopped) {
                    // The connection was lost; reconnecting leads to another round
                    LOGGER.debug("Synchronization with Overleaf interrupted", e);
                    if (beginReconnect()) {
                        // Its close event was ignored, as it came before the start or during the previous reconnect
                        reconnect(Localization.lang("Connection to Overleaf lost"));
                    }
                    return;
                }
                LOGGER.warn("Synchronization with Overleaf failed", e);
                stop(e.getMessage());
            }
        }, delayMillis, TimeUnit.MILLISECONDS);
    }

    // [impl->req~overleaf.synchronize~1]
    private void synchronize() throws IOException {
        for (int round = 0; round < MAX_ROUNDS && !stopped; round++) {
            FileSnapshot snapshot = FileSnapshot.read(file);
            String local = readFile();
            if (local.equals(synced) && !remoteChanged) {
                return;
            }
            // Reset before fetching: a change arriving after the fetch must lead to another round
            remoteChanged = false;
            Remote remote = fetch();
            String merged = TextMerge.merge(synced, local, remote.content());
            if (!merged.equals(remote.content())) {
                push(remote, merged);
            }
            if (!merged.equals(local)) {
                try {
                    writeFile(merged, snapshot);
                } catch (FileChangedException e) {
                    // Saved again meanwhile. The ancestor stays: the file does not hold the merge result.
                    LOGGER.debug("Library file changed while synchronizing; trying again", e);
                    continue;
                }
            }
            synced = merged;
        }
    }

    private Remote fetch() throws IOException {
        JsonNode answer = currentSocket().call("joinDoc", currentDocument().id());
        return new Remote(String.join("\n", OverleafSocket.decode(answer.path(0))), answer.path(1).asInt());
    }

    /// Sends the difference and waits until the server has applied it, so that the next [#fetch] contains it.
    private void push(Remote remote, String merged) throws IOException {
        String documentId = currentDocument().id();
        ObjectNode update = OverleafSocket.MAPPER.createObjectNode();
        update.put("doc", documentId);
        update.set("op", OverleafSocket.MAPPER.valueToTree(TextMerge.operations(remote.content(), merged)));
        update.put("v", remote.version());
        CompletableFuture<Void> applied = new CompletableFuture<>();
        ownUpdateApplied = applied;
        try {
            currentSocket().call("applyOtUpdate", documentId, update);
            applied.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(Localization.lang("Interrupted while waiting for Overleaf"), e);
        } catch (ExecutionException e) {
            throw new IOException(String.valueOf(e.getCause() == null ? e.getMessage() : e.getCause().getMessage()), e);
        } catch (TimeoutException e) {
            throw new IOException(Localization.lang("Overleaf did not answer in time"), e);
        } finally {
            ownUpdateApplied = null;
        }
    }

    private void onEvent(String name, JsonNode arguments) {
        switch (name) {
            case "otUpdateApplied" -> {
                JsonNode update = arguments.path(0);
                OverleafDocument joined = document;
                if (joined == null || !joined.id().equals(update.path("doc").asString(""))) {
                    return;
                }
                if (update.has("op")) {
                    // A collaborator's change. Its content is not used: the next round fetches the document.
                    remoteChanged = true;
                    collaboratorQuietUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(COLLABORATOR_QUIET_MILLIS);
                    scheduleRound(COLLABORATOR_QUIET_MILLIS);
                } else {
                    // The confirmation of an own change carries only the version
                    CompletableFuture<Void> applied = ownUpdateApplied;
                    if (applied != null) {
                        applied.complete(null);
                    }
                }
            }
            case "otUpdateError" -> {
                String message = Localization.lang("Overleaf refused the change: %0", arguments.path(0).asString(arguments.path(0).toString()));
                CompletableFuture<Void> applied = ownUpdateApplied;
                if (applied != null) {
                    applied.completeExceptionally(new IOException(message));
                } else {
                    stop(message);
                }
            }
            case OverleafSocket.CLOSED,
                 "forceDisconnect",
                 "reconnectGracefully" -> {
                // A round waiting for its confirmation would keep the reconnect waiting, too
                CompletableFuture<Void> applied = ownUpdateApplied;
                if (applied != null) {
                    applied.completeExceptionally(new IOException(Localization.lang("Connection to Overleaf lost")));
                }
                // Before the start, the first round notices the lost connection.
                // While reconnecting, the event stems from a failed attempt.
                if (started && !stopped && beginReconnect()) {
                    executor.execute(() -> reconnect(arguments.path(0).asString(Localization.lang("Connection to Overleaf lost"))));
                }
            }
            default ->
                    LOGGER.trace("Ignoring event {} of Overleaf", name);
        }
    }

    /// @return whether the caller has to reconnect: no reconnect is running yet
    private synchronized boolean beginReconnect() {
        if (reconnecting) {
            return false;
        }
        reconnecting = true;
        return true;
    }

    /// Server restarts and network hiccups are common. The ancestor is kept, so what changed on either side while
    /// offline is merged by the round following the reconnect.
    // [impl->req~overleaf.reconnect~1]
    private void reconnect(String reason) {
        for (int attempt = 0; attempt < MAX_RECONNECTS && !stopped; attempt++) {
            closeSocket();
            try {
                OverleafSocket opened = open();
                try {
                    opened.awaitProject();
                } catch (IOException e) {
                    opened.close();
                    throw e;
                }
                socket = opened;
                if (stopped) {
                    opened.close();
                }
                reconnecting = false;
                remoteChanged = true;
                scheduleRound(FILE_QUIET_MILLIS);
                return;
            } catch (IOException e) {
                LOGGER.debug("Could not reconnect to Overleaf", e);
            }
            try {
                TimeUnit.SECONDS.sleep(RECONNECT_DELAY_SECONDS);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        stop(reason);
    }

    private void stop(@Nullable String reason) {
        if (stopped) {
            return;
        }
        close();
        onStopped.accept(reason == null ? "" : reason);
    }

    @Override
    public void close() {
        stopped = true;
        fileMonitor.removeListener(file, this);
        closeSocket();
        executor.shutdownNow();
    }

    private void closeSocket() {
        OverleafSocket current = socket;
        if (current != null) {
            current.close();
        }
    }

    private OverleafSocket currentSocket() throws IOException {
        OverleafSocket current = socket;
        if (current == null) {
            throw new IOException(Localization.lang("Not connected to Overleaf"));
        }
        return current;
    }

    private OverleafDocument currentDocument() throws IOException {
        OverleafDocument current = document;
        if (current == null) {
            throw new IOException(Localization.lang("Not connected to Overleaf"));
        }
        return current;
    }

    /// Overleaf separates lines by `\n`; the file keeps the line separator it has.
    private String readFile() throws IOException {
        String content = Files.readString(file, charset);
        if (content.contains("\r\n")) {
            lineSeparator = "\r\n";
        }
        return content.replace("\r\n", "\n");
    }

    /// @param expected the state the file was in when it was read; a file changed since is not overwritten
    /// @throws FileChangedException if the file is not in the expected state anymore
    private void writeFile(String content, @Nullable FileSnapshot expected) throws IOException {
        ByteBuffer bytes;
        try {
            // Not getBytes: that replaces what the encoding cannot represent, and the replacement would go to Overleaf
            bytes = charset.newEncoder().encode(CharBuffer.wrap(content.replace("\n", lineSeparator)));
        } catch (CharacterCodingException e) {
            throw new IOException(Localization.lang("The encoding %0 of the library cannot represent the content of the Overleaf document.", charset.displayName()), e);
        }
        try (OutputStream out = new AtomicFileOutputStream(file, false, expected)) {
            out.write(bytes.array(), bytes.arrayOffset(), bytes.remaining());
        }
    }
}
