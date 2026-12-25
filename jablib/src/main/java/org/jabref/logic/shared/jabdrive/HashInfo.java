package org.jabref.logic.shared.jabdrive;

import org.jspecify.annotations.NullMarked;

/// The revision of an entry as the server holds it.
///
/// @param id      the entry's id ([org.jabref.model.entry.SharedBibEntryData#getSharedIdAsString()])
/// @param version the entry's version ([org.jabref.model.entry.SharedBibEntryData#getVersion()])
/// @param hash    the server's checksum of the entry's content, see [EntryCodec#hash]
@NullMarked
public record HashInfo(
        String id,
        int version,
        String hash) {
}
