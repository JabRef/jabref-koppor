package org.jabref.logic.shared.jabdrive;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// One entry on its way between client and server.
///
/// From the server, it is the entry's current revision. To the server, `version` is the version the
/// client's change is based on (`0` for an entry the server does not know yet) and `hash` is ignored.
///
/// @param bibtex the entry as BibTeX string (see ADR-0028); `null` marks a tombstone
@NullMarked
public record EntryUpdate(
        String id,
        int version,
        String hash,
        @Nullable String bibtex) {

    public boolean isTombstone() {
        return bibtex == null;
    }
}
