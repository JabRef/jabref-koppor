package org.jabref.logic.shared.jabdrive;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jabref.logic.importer.ParseException;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.entry.BibEntry;

import io.github.thibaultmeyer.cuid.CUID;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// The server side of the JabDrive synchronization of one library: the current revision of every
/// entry, the tombstones of the deleted ones, and the global (logical) clock.
///
/// The state lives in memory only.
// ponytail: neither persisted nor are tombstones ever dropped - persist it (and expire tombstones) once a server has to survive a restart
@NullMarked
public class SyncState implements JabDrive {

    private static final Logger LOGGER = LoggerFactory.getLogger(SyncState.class);

    /// @param updatedAt the value of the global clock when this revision was stored
    /// @param bibtex    `null` for a tombstone
    private record Revision(int version, long updatedAt, String hash, @Nullable String bibtex) {
    }

    private final EntryCodec codec;
    private final String id = CUID.randomCUID2().toString();
    private final Map<String, Revision> revisions = new HashMap<>();
    private long clock;

    public SyncState(EntryCodec codec) {
        this.codec = codec;
    }

    /// Starts with the entries of the given library. Later changes of that library are not picked up:
    /// the server does not change data on its own, every change comes in through [#push].
    public SyncState(EntryCodec codec, BibDatabaseContext context) {
        this(codec);
        for (BibEntry entry : context.getDatabase().getEntriesSnapshot()) {
            try {
                String bibtex = codec.toBibtex(entry, context.getMode());
                store(CUID.randomCUID2().toString(), 1, hash(bibtex), bibtex);
            } catch (IOException | IllegalArgumentException e) {
                LOGGER.warn("Entry {} cannot be offered for synchronization", entry.getCitationKey().orElse(""), e);
            }
        }
    }

    @Override
    public synchronized Changes pull(long since) {
        List<EntryUpdate> updates = revisions.entrySet().stream()
                                             .filter(revision -> revision.getValue().updatedAt() > since)
                                             .sorted(Comparator.comparingLong(revision -> revision.getValue().updatedAt()))
                                             .map(revision -> toUpdate(revision.getKey(), revision.getValue()))
                                             .toList();
        return new Changes(id, clock, updates);
    }

    /// Takes over every change that is based on the current version of its entry (optimistic offline lock).
    ///
    /// @throws IllegalArgumentException if an update is malformed - nothing is stored then
    @Override
    public synchronized PushResult push(List<EntryUpdate> updates) {
        List<String> hashes = new ArrayList<>();
        for (EntryUpdate update : updates) {
            if ((update.id() == null) || update.id().isBlank()) {
                throw new IllegalArgumentException("Update without id");
            }
            hashes.add(update.isTombstone() ? "" : hash(update.bibtex()));
        }

        List<HashInfo> accepted = new ArrayList<>();
        List<EntryUpdate> rejected = new ArrayList<>();
        for (int i = 0; i < updates.size(); i++) {
            EntryUpdate update = updates.get(i);
            String hash = hashes.get(i);
            Revision current = revisions.get(update.id());
            if (current == null) {
                if (update.isTombstone()) {
                    // Nothing to delete
                    accepted.add(new HashInfo(update.id(), update.version(), hash));
                } else {
                    accepted.add(store(update.id(), 1, hash, update.bibtex()));
                }
            } else if (current.hash().equals(hash)) {
                // [impl->req~jabdrive.idempotent-push~1]
                // The same content again: the answer to an earlier push got lost, or two clients made the same change
                accepted.add(new HashInfo(update.id(), current.version(), hash));
            } else if (current.version() == update.version()) {
                accepted.add(store(update.id(), current.version() + 1, hash, update.bibtex()));
            } else {
                // [impl->req~jabdrive.concurrent-edit-detection~1]
                rejected.add(toUpdate(update.id(), current));
            }
        }
        return new PushResult(accepted, rejected);
    }

    private HashInfo store(String entryId, int version, String hash, @Nullable String bibtex) {
        clock++;
        revisions.put(entryId, new Revision(version, clock, hash, bibtex));
        return new HashInfo(entryId, version, hash);
    }

    /// The checksum is computed here, on the server: clients compare it with their own to verify the transfer
    private String hash(String bibtex) {
        try {
            return EntryCodec.hash(codec.fromBibtex(bibtex));
        } catch (ParseException e) {
            throw new IllegalArgumentException("Not a BibTeX entry: " + bibtex, e);
        }
    }

    private static EntryUpdate toUpdate(String entryId, Revision revision) {
        return new EntryUpdate(entryId, revision.version(), revision.hash(), revision.bibtex());
    }
}
