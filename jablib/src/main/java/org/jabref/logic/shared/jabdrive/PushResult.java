package org.jabref.logic.shared.jabdrive;

import java.util.List;

import org.jspecify.annotations.NullMarked;

/// The answer to a push.
///
/// @param accepted the new revisions of the entries the server took over
/// @param rejected the server's current revisions of the entries whose pushed change was based on
///                 an outdated version - the client merges them like pulled changes
@NullMarked
public record PushResult(
        List<HashInfo> accepted,
        List<EntryUpdate> rejected) {
}
