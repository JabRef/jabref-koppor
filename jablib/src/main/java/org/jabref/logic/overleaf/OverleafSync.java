package org.jabref.logic.overleaf;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.jabref.logic.exporter.AtomicFileOutputStream;
import org.jabref.logic.exporter.FileChangedException;
import org.jabref.logic.util.io.FileSnapshot;
import org.jabref.model.util.FileUpdateListener;
import org.jabref.model.util.FileUpdateMonitor;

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
public class OverleafSync implements FileUpdateListener, AutoCloseable {

    /// Which side to take when file and document differ at the start, where there is no common ancestor yet
    public enum Start {
        USE_OVERLEAF,
        USE_LIBRARY
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(OverleafSync.class);
    private static final int TIMEOUT_SECONDS = 30;
    private static final int DEBOUNCE_MILLIS = 500;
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
    private final AtomicBoolean roundScheduled = new AtomicBoolean();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "JabRef Overleaf synchronization");
        thread.setDaemon(true);
        return thread;
    });

    private volatile @Nullable OverleafSocket socket;
    private volatile @Nullable OverleafDocument document;
    private volatile @Nullable CompletableFuture<Void> ownUpdateApplied;
    private volatile boolean remoteChanged;
    private volatile boolean stopped;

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
        OverleafSocket opened = client.open(project, this::onEvent);
        socket = opened;
        return OverleafDocument.bibliographiesOf(opened.awaitProject());
    }

    /// @return whether the document differs from the library file, in which case [#start] needs to know which to take
    public boolean join(OverleafDocument document) throws IOException {
        this.document = document;
        synced = fetch().content();
        return !synced.equals(readFile());
    }

    public void start(Start start) throws IOException {
        if (start == Start.USE_OVERLEAF && !synced.equals(readFile())) {
            // No snapshot to check against: the user just chose to replace the content of the file
            writeFile(synced, null);
        }
        // With USE_LIBRARY, the document is the ancestor, which makes the whole difference a change of the file
        fileMonitor.addListenerForFile(file, this);
        scheduleRound();
    }

    @Override
    public void fileUpdated() {
        scheduleRound();
    }

    /// Several events in a row (a save writes more than once, a collaborator types) are handled by a single round.
    private void scheduleRound() {
        if (!stopped && roundScheduled.compareAndSet(false, true)) {
            executor.schedule(() -> {
                roundScheduled.set(false);
                try {
                    synchronize();
                } catch (IOException | RuntimeException e) {
                    LOGGER.warn("Synchronization with Overleaf failed", e);
                    stop(e.getMessage());
                }
            }, DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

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
            throw new IOException("Interrupted while sending to Overleaf", e);
        } catch (ExecutionException e) {
            throw new IOException(e.getCause().getMessage(), e.getCause());
        } catch (TimeoutException e) {
            throw new IOException("Overleaf did not confirm the change in time", e);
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
                    scheduleRound();
                } else {
                    // The confirmation of an own change carries only the version
                    CompletableFuture<Void> applied = ownUpdateApplied;
                    if (applied != null) {
                        applied.complete(null);
                    }
                }
            }
            case "otUpdateError" -> {
                String message = "Overleaf refused the change: " + arguments.path(0).asString(arguments.path(0).toString());
                CompletableFuture<Void> applied = ownUpdateApplied;
                if (applied != null) {
                    applied.completeExceptionally(new IOException(message));
                } else {
                    stop(message);
                }
            }
            case OverleafSocket.CLOSED, "forceDisconnect", "reconnectGracefully" ->
                    executor.execute(() -> reconnect(arguments.path(0).asString("Connection to Overleaf lost")));
            default ->
                    LOGGER.trace("Ignoring event {} of Overleaf", name);
        }
    }

    /// Server restarts and network hiccups are common. The ancestor is kept, so what changed on either side while
    /// offline is merged by the round following the reconnect.
    private void reconnect(String reason) {
        for (int attempt = 0; attempt < MAX_RECONNECTS && !stopped; attempt++) {
            closeSocket();
            try {
                OverleafSocket opened = client.open(project, this::onEvent);
                opened.awaitProject();
                socket = opened;
                remoteChanged = true;
                scheduleRound();
                return;
            } catch (IOException e) {
                LOGGER.debug("Could not reconnect to Overleaf", e);
            }
            try {
                TimeUnit.SECONDS.sleep(RECONNECT_DELAY_SECONDS);
            } catch (InterruptedException e) {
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
            throw new IOException("Not connected to Overleaf");
        }
        return current;
    }

    private OverleafDocument currentDocument() throws IOException {
        OverleafDocument current = document;
        if (current == null) {
            throw new IOException("No Overleaf document chosen");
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
        try (OutputStream out = new AtomicFileOutputStream(file, false, expected)) {
            out.write(content.replace("\n", lineSeparator).getBytes(charset));
        }
    }
}
