package org.jabref.logic.shared.jabdrive;

import java.util.List;

import org.jspecify.annotations.NullMarked;

/// The answer to a pull.
///
/// @param state      identifies the server-side state; a client that synchronized against another
///                   state must not continue, because ids, versions and checkpoints do not carry over
/// @param checkpoint all changes up to this point in the server's logical time are contained
/// @param updates    the entries (and tombstones) changed since the requested checkpoint
@NullMarked
public record Changes(
        String state,
        long checkpoint,
        List<EntryUpdate> updates) {
}
