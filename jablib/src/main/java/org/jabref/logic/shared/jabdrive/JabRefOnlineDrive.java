package org.jabref.logic.shared.jabdrive;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.jabref.logic.importer.ParseException;
import org.jabref.logic.jabrefonline.JabRefOnlineClient;
import org.jabref.logic.jabrefonline.OnlineChanges;
import org.jabref.logic.jabrefonline.OnlineDocument;
import org.jabref.model.database.BibDatabaseMode;
import org.jabref.model.entry.BibEntry;

import org.jspecify.annotations.NullMarked;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// JabRef Online as JabDrive server: the documents of the logged-in user are the library.
///
/// - The id of a document is the id of the entry, its generation the version.
/// - The checkpoint is the modification date of the latest change, in milliseconds.
/// - The checksum is computed here, from the entry as JabRef Online returns it: JabRef Online hashes its own
///   representation of a document, which cannot be compared with an entry.
@NullMarked
public class JabRefOnlineDrive implements JabDrive {

    private static final Logger LOGGER = LoggerFactory.getLogger(JabRefOnlineDrive.class);

    private final JabRefOnlineClient client;
    private final EntryCodec codec;
    private long lastCheckpoint;

    /// @param client logged in
    public JabRefOnlineDrive(JabRefOnlineClient client, EntryCodec codec) {
        this.client = client;
        this.codec = codec;
    }

    @Override
    public Changes pull(long since) throws IOException {
        Changes changes = getChanges(since);
        lastCheckpoint = changes.checkpoint();
        return changes;
    }

    /// @return the new revision; empty if JabRef Online refused the change
    private Optional<OnlineDocument> push(EntryUpdate update) throws IOException {
        String bibtex = update.bibtex();
        if (bibtex == null) {
            return client.delete(update.id(), update.version());
        }
        BibEntry entry;
        try {
            entry = codec.fromBibtex(bibtex);
        } catch (ParseException e) {
            throw new IOException(e);
        }
        return (update.version() == 0)
               ? client.add(update.id(), entry)
               : client.update(update.id(), update.version(), entry);
    }

    @Override
    public PushResult push(List<EntryUpdate> updates) throws IOException {
        List<HashInfo> accepted = new ArrayList<>();
        Set<String> refused = new HashSet<>();
        // ponytail: one request per entry - one request with all mutations, once synchronizing a big library takes too long
        for (EntryUpdate update : updates) {
            Optional<OnlineDocument> revision;
            try {
                revision = push(update);
            } catch (IOException e) {
                if (accepted.isEmpty()) {
                    throw e;
                }
                // What JabRef Online took over so far must not be pushed again
                throw new PartialPushException(new PushResult(accepted, List.of()), e);
            }
            revision.ifPresentOrElse(
                    document -> accepted.add(new HashInfo(document.id(), document.generation(), (document.entry() == null) ? "" : EntryCodec.hash(document.entry()))),
                    () -> refused.add(update.id()));
        }
        if (refused.isEmpty()) {
            return new PushResult(accepted, List.of());
        }
        // JabRef Online does not tell what it holds instead. Usually, that is among the changes since the last pull.
        // ponytail: otherwise - a conflict that was not resolved in an earlier session - everything is fetched;
        // a query for single documents that also returns deleted ones, once that takes too long
        List<EntryUpdate> rejected = new ArrayList<>();
        for (long since : new long[] {lastCheckpoint, 0}) {
            if (!refused.isEmpty()) {
                for (EntryUpdate update : getChanges(since).updates()) {
                    if (refused.remove(update.id())) {
                        rejected.add(update);
                    }
                }
            }
        }
        if (!refused.isEmpty()) {
            throw new IOException("JabRef Online refused the changes of " + refused + " without offering what it holds instead");
        }
        return new PushResult(accepted, rejected);
    }

    private Changes getChanges(long since) throws IOException {
        OnlineChanges changes = client.getChanges((since == 0) ? null : Instant.ofEpochMilli(since));
        List<EntryUpdate> updates = new ArrayList<>();
        for (OnlineDocument document : changes.documents()) {
            BibEntry entry = document.entry();
            if (entry == null) {
                updates.add(new EntryUpdate(document.id(), document.generation(), "", null));
                continue;
            }
            try {
                // The mode only decides on the order of the fields
                updates.add(new EntryUpdate(document.id(), document.generation(), EntryCodec.hash(entry), codec.toBibtex(entry, BibDatabaseMode.BIBLATEX)));
            } catch (IOException e) {
                LOGGER.warn("Document {} of JabRef Online cannot be written as BibTeX and is not synchronized", document.id(), e);
            }
        }
        return new Changes(changes.userId(), (changes.checkpoint() == null) ? since : changes.checkpoint().toEpochMilli(), updates);
    }
}
