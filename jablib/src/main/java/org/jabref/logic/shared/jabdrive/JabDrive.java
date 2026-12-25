package org.jabref.logic.shared.jabdrive;

import java.io.IOException;
import java.util.List;

import org.jspecify.annotations.NullMarked;

/// The interface a JabDrive server offers to its clients.
@NullMarked
public interface JabDrive {

    /// @param since the checkpoint of the last pull; `0` for everything
    Changes pull(long since) throws IOException;

    PushResult push(List<EntryUpdate> updates) throws IOException;
}
