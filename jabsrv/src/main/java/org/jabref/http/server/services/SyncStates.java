package org.jabref.http.server.services;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.jabref.logic.shared.jabdrive.SyncState;

import org.jspecify.annotations.NullMarked;

/// The JabDrive synchronization states of the served libraries. They live as long as the server.
@NullMarked
public class SyncStates {

    private final Map<String, SyncState> states = new ConcurrentHashMap<>();

    /// @param initialState creates the state at the first synchronization of the library
    public SyncState get(String libraryId, Supplier<SyncState> initialState) {
        return states.computeIfAbsent(libraryId, _ -> initialState.get());
    }
}
