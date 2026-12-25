package org.jabref.logic.shared.jabdrive;

import java.io.IOException;
import java.util.List;

import org.jabref.logic.jabrefonline.FakeJabRefOnline;
import org.jabref.logic.jabrefonline.JabRefOnlineClient;
import org.jabref.logic.shared.SynchronizationEventListenerTest;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.field.StandardField;
import org.jabref.model.entry.types.StandardEntryType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/// Two clients against JabRef Online - the scenarios of [JabDriveSynchronizerTest] that depend on the server
class JabRefOnlineDriveTest {

    private FakeJabRefOnline server;
    private BibDatabaseContext clientContextA;
    private BibDatabaseContext clientContextB;
    private JabDriveSynchronizer synchronizerA;
    private JabDriveSynchronizer synchronizerB;
    private SynchronizationEventListenerTest eventListenerB;

    @BeforeEach
    void setUp() throws IOException {
        server = new FakeJabRefOnline();
        clientContextA = new BibDatabaseContext();
        synchronizerA = createSynchronizer(clientContextA);
        clientContextB = new BibDatabaseContext();
        synchronizerB = createSynchronizer(clientContextB);
        eventListenerB = new SynchronizationEventListenerTest();
        synchronizerB.registerListener(eventListenerB);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private JabDriveSynchronizer createSynchronizer(BibDatabaseContext context) throws IOException {
        EntryCodec codec = SyncStateTest.createCodec();
        JabRefOnlineClient client = new JabRefOnlineClient(server.getApi());
        client.login(FakeJabRefOnline.EMAIL, FakeJabRefOnline.PASSWORD);
        return new JabDriveSynchronizer(context, new JabRefOnlineDrive(client, codec), codec);
    }

    /// Both clients hold the entry, synchronized
    private BibEntry[] shareEntry() throws IOException {
        BibEntry entryOfClientA = new BibEntry(StandardEntryType.InProceedings)
                .withField(StandardField.AUTHOR, "Michael J. Wirthlin and Brad L. Hutchings")
                .withField(StandardField.TITLE, "The nano processor: a low resource reconfigurable processor")
                .withField(StandardField.YEAR, "1994")
                .withCitationKey("nanoproc1994")
                .withUserComments("% A comment\n");
        clientContextA.getDatabase().insertEntry(entryOfClientA);
        synchronizerA.synchronize();
        synchronizerB.synchronize();
        return new BibEntry[] {entryOfClientA, clientContextB.getDatabase().getEntries().getFirst()};
    }

    @Test
    void insertionReachesOtherClient() throws IOException {
        BibEntry[] entries = shareEntry();

        assertEquals(clientContextA.getDatabase().getEntries(), clientContextB.getDatabase().getEntries());
        assertEquals(entries[0].getSharedBibEntryData(), entries[1].getSharedBibEntryData());
        assertEquals(1, entries[1].getSharedBibEntryData().getVersion());
    }

    @Test
    void changeReachesOtherClient() throws IOException {
        BibEntry[] entries = shareEntry();

        entries[0].setField(StandardField.YEAR, "2026");
        entries[0].clearField(StandardField.AUTHOR);
        synchronizerA.synchronize();
        synchronizerB.synchronize();

        assertEquals(clientContextA.getDatabase().getEntries(), clientContextB.getDatabase().getEntries());
        assertEquals(2, entries[1].getSharedBibEntryData().getVersion());
        assertNull(eventListenerB.getUpdateRefusedEvent());
    }

    @Test
    void deletionReachesOtherClient() throws IOException {
        BibEntry[] entries = shareEntry();

        clientContextA.getDatabase().removeEntry(entries[0]);
        synchronizerA.synchronize();
        synchronizerB.synchronize();

        assertEquals(List.of(), clientContextB.getDatabase().getEntries());
    }

    @Test
    void concurrentChangeIsReportedAsConflict() throws IOException {
        BibEntry[] entries = shareEntry();

        entries[0].setField(StandardField.YEAR, "2026");
        entries[1].setField(StandardField.YEAR, "2027");
        synchronizerA.synchronize();
        synchronizerB.synchronize();

        assertEquals(entries[1], eventListenerB.getUpdateRefusedEvent().localBibEntry());
        assertEquals(entries[0], eventListenerB.getUpdateRefusedEvent().sharedBibEntry());
        assertEquals("2027", entries[1].getField(StandardField.YEAR).orElseThrow());
    }

    @Test
    void unresolvedConflictIsReportedAgainAfterRestart() throws IOException {
        BibEntry[] entries = shareEntry();
        entries[0].setField(StandardField.YEAR, "2026");
        entries[1].setField(StandardField.YEAR, "2027");
        synchronizerA.synchronize();
        synchronizerB.synchronize();

        // The library of client B is loaded again: all that is left is the state in its metadata
        JabDriveSynchronizer restarted = createSynchronizer(clientContextB);
        SynchronizationEventListenerTest eventListener = new SynchronizationEventListenerTest();
        restarted.registerListener(eventListener);
        restarted.synchronize();

        assertEquals(entries[0], eventListener.getUpdateRefusedEvent().sharedBibEntry());
        assertEquals("2027", entries[1].getField(StandardField.YEAR).orElseThrow());
    }

    @Test
    void pushBasedOnOutdatedVersionIsAnsweredWithTheCurrentRevision() throws IOException {
        BibEntry[] entries = shareEntry();
        String id = entries[0].getSharedBibEntryData().getSharedIdAsString();
        JabRefOnlineClient client = new JabRefOnlineClient(server.getApi());
        client.login(FakeJabRefOnline.EMAIL, FakeJabRefOnline.PASSWORD);
        JabRefOnlineDrive drive = new JabRefOnlineDrive(client, SyncStateTest.createCodec());
        long checkpoint = drive.pull(0).checkpoint();
        // After the pull, the entry gets its second version
        entries[1].setField(StandardField.YEAR, "2027");
        synchronizerB.synchronize();

        PushResult result = drive.push(List.of(new EntryUpdate(id, 1, "", "@InProceedings{nanoproc1994, year = {2028}}")));

        assertEquals(List.of(), result.accepted());
        assertEquals(List.of(id), result.rejected().stream().map(EntryUpdate::id).toList());
        assertEquals(drive.pull(checkpoint).updates(), result.rejected());
    }
}
