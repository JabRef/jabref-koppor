package org.jabref.logic.shared.jabdrive;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Function;

import org.jabref.logic.importer.ParseException;
import org.jabref.logic.shared.DBMSSynchronizer;
import org.jabref.logic.shared.event.SharedEntriesNotPresentEvent;
import org.jabref.logic.shared.event.UpdateRefusedEvent;
import org.jabref.model.database.BibDatabase;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.SharedBibEntryData;
import org.jabref.model.entry.event.EntriesEventSource;

import com.google.common.eventbus.EventBus;
import io.github.thibaultmeyer.cuid.CUID;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Synchronizes a local library with a JabDrive server in "pull-merge-push cycles" - the JabDrive counterpart of
/// [DBMSSynchronizer], sharing its concepts:
///
/// - The id and the version of an entry are kept in its [SharedBibEntryData].
/// - A conflict is reported as [UpdateRefusedEvent] and resolved by [#synchronizeSharedEntry].
/// - Entries deleted on the server are reported as [SharedEntriesNotPresentEvent].
///
/// Other than the SQL synchronization, nothing is written while the user works: the library is compared with the
/// state of the last synchronization when [#synchronize] is called. An entry whose checksum differs from then is
/// dirty, an entry without known id is new, and a known id without entry is a deletion. That state is kept in the
/// library's metadata, so that it is saved (or discarded) together with the entries it describes.
///
/// The requests to the server run on the caller's thread. Reading and changing the library runs on the executor
/// given - the caller's thread, if none is given.
@NullMarked
public class JabDriveSynchronizer {

    /// The key of the synchronization state in the library's metadata
    public static final String META_DATA_KEY = "jabDrive";

    private static final Logger LOGGER = LoggerFactory.getLogger(JabDriveSynchronizer.class);

    private static final int MAX_ROUNDS = 3;

    /// An entry as of the last synchronization. The hash is the client's own, the citation key helps to find the
    /// entry again after a restart.
    private record Synced(int version, String hash, String citationKey) {
    }

    private final BibDatabaseContext context;
    private final BibDatabase database;
    private final JabDrive remote;
    private final EntryCodec codec;
    private final Executor libraryExecutor;
    private final EventBus eventBus = new EventBus();

    private String serverState = "";
    private long checkpoint;
    private final Map<String, Synced> synced = new LinkedHashMap<>();
    /// Entries keeping their local state until the user merged them (see [UpdateRefusedEvent])
    private final Set<String> idsInConflict = new HashSet<>();
    /// Ids generated here whose push is not confirmed yet
    private final Set<String> mintedIds = new HashSet<>();

    public JabDriveSynchronizer(BibDatabaseContext context, JabDrive remote, EntryCodec codec) {
        this(context, remote, codec, Runnable::run);
    }

    /// @param libraryExecutor runs what reads or changes the library and returns when that is done - for a library
    ///                        shown in the user interface, on the thread of the user interface
    public JabDriveSynchronizer(BibDatabaseContext context, JabDrive remote, EntryCodec codec, Executor libraryExecutor) {
        this.libraryExecutor = libraryExecutor;
        this.context = context;
        this.database = context.getDatabase();
        this.remote = remote;
        this.codec = codec;
        loadState();
        restoreIdentities();
    }

    public void registerListener(Object listener) {
        eventBus.register(listener);
    }

    /// Runs pull-merge-push cycles until the server took over every local change that is not in conflict.
    ///
    /// @throws IOException if the server cannot be reached or is not the one this library was synchronized with
    public synchronized void synchronize() throws IOException {
        for (int round = 0; round < MAX_ROUNDS; round++) {
            Changes changes = remote.pull(checkpoint);
            if (!serverState.isEmpty() && !serverState.equals(changes.state())) {
                // Ids, versions and the checkpoint belong to the other state - continuing would duplicate entries
                throw new IOException("The JabDrive server does not hold the state this library was synchronized with");
            }
            serverState = changes.state();
            boolean rejected;
            try {
                libraryExecutor.execute(() -> merge(changes.updates()));
                if (idsInConflict.isEmpty()) {
                    checkpoint = changes.checkpoint();
                }
                // Otherwise, the changes are pulled again: a conflict is kept in memory only, and the entry needs
                // the revision of the server also if the user takes the local change back instead of merging.
                rejected = push();
            } finally {
                // Also if the push failed: the library has to be saved with the state of what was merged into it
                libraryExecutor.execute(this::storeState);
            }
            if (!rejected) {
                return;
            }
        }
        LOGGER.info("The JabDrive server keeps changing - remaining local changes are pushed with the next synchronization");
    }

    /// Pushes the merged entry of a resolved conflict - the counterpart of
    /// [org.jabref.logic.shared.DatabaseSynchronizer#synchronizeSharedEntry].
    ///
    /// @param merged a detached copy, carrying the id and the version of the shared entry it was merged with
    public synchronized void synchronizeSharedEntry(BibEntry merged) throws IOException {
        SharedBibEntryData shared = merged.getSharedBibEntryData();
        String id = shared.getSharedIdAsString();
        PushResult result = remote.push(List.of(new EntryUpdate(id, shared.getVersion(), "", codec.toBibtex(merged, context.getMode()))));
        libraryExecutor.execute(() -> {
            idsInConflict.remove(id);
            if (result.accepted().isEmpty()) {
                // The shared entry changed once more: the conflict is reported again
                merge(result.rejected());
            } else {
                HashInfo accepted = result.accepted().getFirst();
                BibEntry local = Optional.ofNullable(localEntriesById().get(id)).orElseGet(() -> {
                    database.insertEntry(merged, EntriesEventSource.SHARED);
                    return merged;
                });
                if (local != merged) {
                    overwrite(local, merged);
                }
                setRevision(local, accepted.id(), accepted.version(), accepted.hash());
            }
            storeState();
        });
    }

    private void merge(List<EntryUpdate> updates) {
        if (updates.isEmpty()) {
            return;
        }
        Map<String, BibEntry> localById = localEntriesById();
        List<BibEntry> removed = new ArrayList<>();
        for (EntryUpdate update : updates) {
            applyRemote(update, localById, removed);
        }
        if (!removed.isEmpty()) {
            eventBus.post(new SharedEntriesNotPresentEvent(context, removed));
            database.removeEntries(removed, EntriesEventSource.SHARED);
        }
    }

    /// The merge phase for one entry, see "Merge Phase" in `remote-storage-jabdrive.md`
    private void applyRemote(EntryUpdate update, Map<String, BibEntry> localById, List<BibEntry> removed) {
        String id = update.id();
        if (idsInConflict.contains(id)) {
            return;
        }
        BibEntry local = localById.get(id);
        Synced base = synced.get(id);
        if (local == null) {
            if (update.isTombstone()) {
                synced.remove(id);
                return;
            }
            if ((base != null) && (base.version() >= update.version())) {
                // Deleted here; the tombstone is pushed next
                return;
            }
            // Unknown here - or deleted here, but changed there meanwhile: the other side's work is kept
            parse(update).ifPresent(remoteEntry -> {
                // The same entry may already be here without id - a library that existed on both sides before
                BibEntry target = findUnsynchronized(update.hash()).orElseGet(() -> {
                    database.insertEntry(remoteEntry, EntriesEventSource.SHARED);
                    return remoteEntry;
                });
                setRevision(target, id, update.version(), update.hash());
                localById.put(id, target);
            });
            return;
        }

        int localVersion = (base == null) ? 0 : base.version();
        if (update.version() <= localVersion) {
            if (update.version() < localVersion) {
                LOGGER.error("The server has version {} of entry {}, which is older than the local version {}", update.version(), id, localVersion);
            }
            return;
        }
        String localHash = EntryCodec.hash(local);
        boolean dirty = (base == null) || !base.hash().equals(localHash);
        if (update.isTombstone()) {
            synced.remove(id);
            localById.remove(id);
            if (dirty) {
                // As in the SQL synchronization: the user's changes are kept as a new entry
                local.getSharedBibEntryData().setSharedId("");
            } else {
                removed.add(local);
            }
            return;
        }
        // [impl->req~jabdrive.concurrent-edit-detection~1]
        if (dirty && !localHash.equals(update.hash())) {
            parse(update).ifPresent(sharedEntry -> {
                sharedEntry.getSharedBibEntryData().setSharedId(id);
                sharedEntry.getSharedBibEntryData().setVersion(update.version());
                idsInConflict.add(id);
                eventBus.post(new UpdateRefusedEvent(context, local, sharedEntry));
            });
            return;
        }
        if (dirty) {
            // Dirty with the server's checksum: the same change was made on both sides
            setRevision(local, id, update.version(), update.hash());
        } else {
            parse(update).ifPresent(remoteEntry -> {
                overwrite(local, remoteEntry);
                setRevision(local, id, update.version(), update.hash());
            });
        }
    }

    /// @return whether the server rejected a change
    private boolean push() throws IOException {
        List<EntryUpdate> updates = new ArrayList<>();
        Map<String, BibEntry> pushedEntries = new HashMap<>();
        Map<String, String> pushedHashes = new HashMap<>();
        libraryExecutor.execute(() -> collectLocalChanges(updates, pushedEntries, pushedHashes));
        if (updates.isEmpty()) {
            return false;
        }

        PushResult answer;
        IOException failure = null;
        try {
            answer = remote.push(updates);
        } catch (PartialPushException e) {
            answer = e.getResult();
            failure = e.getFailure();
        }
        PushResult result = answer;
        libraryExecutor.execute(() -> {
            for (HashInfo accepted : result.accepted()) {
                BibEntry entry = pushedEntries.get(accepted.id());
                if (entry == null) {
                    synced.remove(accepted.id());
                    continue;
                }
                // Not the hash of the entry as it is now: what the user changed since the push started stays dirty
                setRevision(entry, accepted.id(), accepted.version(), accepted.hash(), pushedHashes.get(accepted.id()));
            }
            merge(result.rejected());
        });
        if (failure != null) {
            throw failure;
        }
        return !result.rejected().isEmpty();
    }

    private void collectLocalChanges(List<EntryUpdate> updates, Map<String, BibEntry> pushedEntries, Map<String, String> pushedHashes) {
        Set<String> presentIds = new HashSet<>();
        for (BibEntry entry : database.getEntriesSnapshot()) {
            SharedBibEntryData shared = entry.getSharedBibEntryData();
            String id = shared.getSharedIdAsString();
            Synced base = synced.get(id);
            if ((base != null) && !presentIds.add(id)) {
                // A second entry with the same id is a new entry
                base = null;
            }
            if (idsInConflict.contains(id)) {
                continue;
            }
            String hash = EntryCodec.hash(entry);
            if ((base != null) && base.hash().equals(hash)) {
                continue;
            }
            String bibtex;
            try {
                bibtex = codec.toBibtex(entry, context.getMode());
            } catch (IOException e) {
                LOGGER.warn("Entry {} cannot be written as BibTeX and is not synchronized", entry.getCitationKey().orElse(""), e);
                continue;
            }
            if ((base == null) && !mintedIds.contains(id)) {
                // New for this server - an id assigned by another synchronization (SQL, another server) does not
                // count. The id is generated here, so that pushing again after a lost answer does not duplicate the entry.
                // [impl->adr~use-cuid2-for-entry-ids~1]
                // [impl->req~jabdrive.sql-compatibility~1]
                id = CUID.randomCUID2().toString();
                shared.setSharedId(id);
                mintedIds.add(id);
            }
            updates.add(new EntryUpdate(id, (base == null) ? 0 : base.version(), "", bibtex));
            pushedEntries.put(id, entry);
            pushedHashes.put(id, hash);
        }
        // Tombstones: the entries of the last synchronization that are gone
        synced.forEach((id, base) -> {
            if (!presentIds.contains(id) && !idsInConflict.contains(id)) {
                updates.add(new EntryUpdate(id, base.version(), "", null));
            }
        });
    }

    private void setRevision(BibEntry entry, String id, int version, String serverHash) {
        setRevision(entry, id, version, serverHash, EntryCodec.hash(entry));
    }

    private void setRevision(BibEntry entry, String id, int version, String serverHash, String localHash) {
        if (!localHash.equals(serverHash)) {
            // Harmless for the synchronization (dirty entries are detected with the local hash), but the
            // entry did not arrive as it was sent
            LOGGER.warn("Entry {} has checksum {} on the server, but {} locally", id, serverHash, localHash);
        }
        entry.getSharedBibEntryData().setSharedId(id);
        entry.getSharedBibEntryData().setVersion(version);
        synced.put(id, new Synced(version, localHash, entry.getCitationKey().orElse("")));
        mintedIds.remove(id);
    }

    /// Changes pulled from the server are not this user's to take back, see [DBMSSynchronizer#overwriteLocalEntry]
    private static void overwrite(BibEntry local, BibEntry remote) {
        DBMSSynchronizer.overwriteLocalEntry(local, remote);
        local.setCommentsBeforeEntry(remote.getUserComments());
    }

    private Optional<BibEntry> parse(EntryUpdate update) {
        try {
            return Optional.of(codec.fromBibtex(update.bibtex()));
        } catch (ParseException e) {
            LOGGER.error("Entry {} of the server cannot be read", update.id(), e);
            return Optional.empty();
        }
    }

    private Map<String, BibEntry> localEntriesById() {
        Map<String, BibEntry> result = new HashMap<>();
        for (BibEntry entry : database.getEntriesSnapshot()) {
            result.putIfAbsent(entry.getSharedBibEntryData().getSharedIdAsString(), entry);
        }
        result.remove("");
        return result;
    }

    private Optional<BibEntry> findUnsynchronized(String hash) {
        return database.getEntriesSnapshot().stream()
                       .filter(entry -> !synced.containsKey(entry.getSharedBibEntryData().getSharedIdAsString()))
                       .filter(entry -> EntryCodec.hash(entry).equals(hash))
                       .findFirst();
    }

    /// Format: the server's state id, the checkpoint, then `id:version:hash:citationKey` for every synchronized entry
    private void loadState() {
        List<String> stored = context.getMetaData().getUnknownMetaData().get(META_DATA_KEY);
        if ((stored == null) || (stored.size() < 2)) {
            return;
        }
        try {
            long storedCheckpoint = Long.parseLong(stored.get(1));
            Map<String, Synced> storedEntries = new LinkedHashMap<>();
            for (String line : stored.subList(2, stored.size())) {
                String[] parts = line.split(":", 4);
                storedEntries.put(parts[0], new Synced(Integer.parseInt(parts[1]), parts[2], parts[3]));
            }
            serverState = stored.getFirst();
            checkpoint = storedCheckpoint;
            synced.putAll(storedEntries);
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            // Starting over is safe: entries with the server's content are recognized by their checksum
            LOGGER.warn("Could not read the JabDrive synchronization state - synchronizing from scratch", e);
        }
    }

    private void storeState() {
        List<String> stored = new ArrayList<>();
        stored.add(serverState);
        stored.add(String.valueOf(checkpoint));
        synced.forEach((id, base) -> stored.add(id + ":" + base.version() + ":" + base.hash() + ":" + base.citationKey()));
        context.getMetaData().putUnknownMetaDataItem(META_DATA_KEY, stored);
    }

    /// After loading a library, its entries do not know their ids. An unchanged entry is found by its checksum, a
    /// changed one (in JabRef or outside) by its citation key. What is not found is a new entry; ids without entry
    /// are deletions.
    private void restoreIdentities() {
        Set<String> openIds = new HashSet<>(synced.keySet());
        List<BibEntry> unmatched = new ArrayList<>();
        for (BibEntry entry : database.getEntriesSnapshot()) {
            // Within one session, the entry still knows its id
            if (!openIds.remove(entry.getSharedBibEntryData().getSharedIdAsString())) {
                unmatched.add(entry);
            }
        }
        restoreIdentities(unmatched, openIds, EntryCodec::hash, Synced::hash);
        restoreIdentities(unmatched, openIds, entry -> entry.getCitationKey().orElse(null), Synced::citationKey);
    }

    private void restoreIdentities(List<BibEntry> unmatched, Set<String> openIds, Function<BibEntry, @Nullable String> entryKey, Function<Synced, String> syncedKey) {
        Map<String, Deque<String>> idsByKey = new HashMap<>();
        for (String id : openIds) {
            idsByKey.computeIfAbsent(syncedKey.apply(synced.get(id)), _ -> new ArrayDeque<>()).add(id);
        }
        Iterator<BibEntry> iterator = unmatched.iterator();
        while (iterator.hasNext()) {
            BibEntry entry = iterator.next();
            Deque<String> ids = idsByKey.get(entryKey.apply(entry));
            if ((ids == null) || ids.isEmpty()) {
                continue;
            }
            String id = ids.poll();
            entry.getSharedBibEntryData().setSharedId(id);
            entry.getSharedBibEntryData().setVersion(synced.get(id).version());
            openIds.remove(id);
            iterator.remove();
        }
    }
}
