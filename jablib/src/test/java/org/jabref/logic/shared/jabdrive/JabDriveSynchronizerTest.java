package org.jabref.logic.shared.jabdrive;

import java.io.IOException;
import java.io.Reader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.jabref.logic.bibtex.FieldPreferences;
import org.jabref.logic.citationkeypattern.CitationKeyPatternPreferences;
import org.jabref.logic.exporter.BibDatabaseWriter;
import org.jabref.logic.exporter.BibWriter;
import org.jabref.logic.exporter.SelfContainedSaveConfiguration;
import org.jabref.logic.importer.ImportFormatPreferences;
import org.jabref.logic.importer.fileformat.BibtexParser;
import org.jabref.logic.shared.SynchronizationEventListenerTest;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.database.event.EntriesAddedEvent;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.BibEntryTypesManager;
import org.jabref.model.entry.field.StandardField;
import org.jabref.model.entry.types.StandardEntryType;
import org.jabref.model.metadata.SaveOrder;

import com.google.common.eventbus.Subscribe;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/// Two clients against one server, modeled on [org.jabref.logic.shared.SynchronizationSimulatorTest]. The server is
/// called directly; the same scenarios over HTTP are in `jabsrv`.
class JabDriveSynchronizerTest {

    private EntryCodec codec;
    private SyncState server;

    private BibDatabaseContext clientContextA;
    private BibDatabaseContext clientContextB;
    private JabDriveSynchronizer synchronizerA;
    private JabDriveSynchronizer synchronizerB;
    private SynchronizationEventListenerTest eventListenerB;

    @BeforeEach
    void setUp() {
        codec = SyncStateTest.createCodec();
        server = new SyncState(codec);

        clientContextA = new BibDatabaseContext();
        synchronizerA = new JabDriveSynchronizer(clientContextA, server, codec);

        clientContextB = new BibDatabaseContext();
        synchronizerB = new JabDriveSynchronizer(clientContextB, server, codec);
        eventListenerB = new SynchronizationEventListenerTest();
        synchronizerB.registerListener(eventListenerB);
    }

    private static BibEntry getBibEntryExample(int index) {
        return new BibEntry(StandardEntryType.InProceedings)
                .withField(StandardField.AUTHOR, "Wirthlin, Michael J and Hutchings, Brad L and Gilson, Kent L " + index)
                .withField(StandardField.TITLE, "The nano processor: a low resource reconfigurable processor " + index)
                .withField(StandardField.YEAR, "199" + index)
                .withCitationKey("nanoproc199" + index);
    }

    /// Both clients hold the example entry, synchronized
    private BibEntry[] shareExampleEntry() throws IOException {
        BibEntry bibEntryOfClientA = getBibEntryExample(1);
        clientContextA.getDatabase().insertEntry(bibEntryOfClientA);
        synchronizerA.synchronize();
        synchronizerB.synchronize();
        return new BibEntry[] {bibEntryOfClientA, clientContextB.getDatabase().getEntries().getFirst()};
    }

    @Test
    void insertionReachesOtherClient() throws Exception {
        BibEntry[] entries = shareExampleEntry();

        assertEquals(clientContextA.getDatabase().getEntries(), clientContextB.getDatabase().getEntries());
        assertEquals(entries[0].getSharedBibEntryData(), entries[1].getSharedBibEntryData());
        assertEquals(1, entries[1].getSharedBibEntryData().getVersion());
    }

    @Test
    void libraryIsChangedThroughTheGivenExecutorOnly() throws Exception {
        shareExampleEntry();
        AtomicBoolean inExecutor = new AtomicBoolean();
        List<Boolean> changesMadeInExecutor = new ArrayList<>();
        BibDatabaseContext context = new BibDatabaseContext();
        context.getDatabase().registerListener(new Object() {
            @Subscribe
            public void listen(EntriesAddedEvent event) {
                changesMadeInExecutor.add(inExecutor.get());
            }
        });

        new JabDriveSynchronizer(context, server, codec, action -> {
            inExecutor.set(true);
            try {
                action.run();
            } finally {
                inExecutor.set(false);
            }
        }).synchronize();

        assertEquals(List.of(true), changesMadeInExecutor);
    }

    @Test
    void changeOfOtherClientArrivesAfterTheConflictingLocalChangeWasTakenBack() throws Exception {
        BibEntry[] entries = shareExampleEntry();
        entries[0].setField(StandardField.YEAR, "2026");
        entries[1].setField(StandardField.YEAR, "2027");
        synchronizerA.synchronize();
        // The conflict is left unresolved
        synchronizerB.synchronize();
        entries[1].setField(StandardField.YEAR, "1991");

        // The library of client B is loaded again: all that is left is the state in its metadata
        new JabDriveSynchronizer(clientContextB, server, codec).synchronize();

        assertEquals("2026", entries[1].getField(StandardField.YEAR).orElseThrow());
    }

    @Test
    void entryTheServerTookBeforeThePushFailedIsKnownAsSynchronized() {
        BibEntry taken = getBibEntryExample(1);
        clientContextA.getDatabase().insertEntry(taken);
        clientContextA.getDatabase().insertEntry(getBibEntryExample(2));
        JabDrive failingAfterTheFirstEntry = new JabDrive() {
            @Override
            public Changes pull(long since) {
                return server.pull(since);
            }

            @Override
            public PushResult push(List<EntryUpdate> updates) throws IOException {
                throw new PartialPushException(server.push(updates.subList(0, 1)), new IOException("Connection lost"));
            }
        };

        assertThrows(IOException.class, new JabDriveSynchronizer(clientContextA, failingAfterTheFirstEntry, codec)::synchronize);

        List<String> state = clientContextA.getMetaData().getUnknownMetaData().get(JabDriveSynchronizer.META_DATA_KEY);
        assertEquals(1, taken.getSharedBibEntryData().getVersion());
        assertEquals(List.of(taken.getSharedBibEntryData().getSharedIdAsString()),
                state.stream().skip(2).map(entry -> entry.split(":")[0]).toList());
    }

    @Test
    void changeReachesOtherClient() throws Exception {
        BibEntry[] entries = shareExampleEntry();

        entries[0].setField(StandardField.YEAR, "2026");
        entries[0].clearField(StandardField.AUTHOR);
        synchronizerA.synchronize();
        synchronizerB.synchronize();

        assertEquals(clientContextA.getDatabase().getEntries(), clientContextB.getDatabase().getEntries());
        assertEquals(2, entries[1].getSharedBibEntryData().getVersion());
        assertNull(eventListenerB.getUpdateRefusedEvent());
    }

    @Test
    void deletionReachesOtherClient() throws Exception {
        BibEntry[] entries = shareExampleEntry();

        clientContextA.getDatabase().removeEntry(entries[0]);
        synchronizerA.synchronize();
        synchronizerB.synchronize();

        assertEquals(List.of(), clientContextB.getDatabase().getEntries());
        assertEquals(List.of(entries[1]), eventListenerB.getSharedEntriesNotPresentEvent().bibEntries());
    }

    @Test
    void unchangedLibraryPushesNothing() throws Exception {
        shareExampleEntry();
        long checkpoint = server.pull(0).checkpoint();

        synchronizerA.synchronize();
        synchronizerB.synchronize();

        assertEquals(checkpoint, server.pull(0).checkpoint());
    }

    @Test
    void concurrentChangesAreReportedAsConflict() throws Exception {
        BibEntry[] entries = shareExampleEntry();

        entries[0].setField(StandardField.YEAR, "2001");
        synchronizerA.synchronize();
        entries[1].setField(StandardField.YEAR, "2016 (in press)");
        synchronizerB.synchronize();

        // As in the SQL synchronization: B keeps its text for the merge dialog, the shared side is untouched by B
        assertNotNull(eventListenerB.getUpdateRefusedEvent());
        assertEquals(entries[1], eventListenerB.getUpdateRefusedEvent().localBibEntry());
        assertEquals(Optional.of("2001"), eventListenerB.getUpdateRefusedEvent().sharedBibEntry().getField(StandardField.YEAR));
        assertEquals(2, eventListenerB.getUpdateRefusedEvent().sharedBibEntry().getSharedBibEntryData().getVersion());
        assertEquals(Optional.of("2016 (in press)"), entries[1].getField(StandardField.YEAR));
        synchronizerA.synchronize();
        assertEquals(Optional.of("2001"), entries[0].getField(StandardField.YEAR));
    }

    // [utest->req~jabdrive.concurrent-edit-detection~1]
    @Test
    void conflictIsKeptUntilMerged() throws Exception {
        BibEntry[] entries = shareExampleEntry();
        entries[0].setField(StandardField.YEAR, "2001");
        synchronizerA.synchronize();
        entries[1].setField(StandardField.YEAR, "2016 (in press)");
        synchronizerB.synchronize();

        // Neither pulled over nor pushed while the user has not merged
        synchronizerB.synchronize();

        assertEquals(Optional.of("2016 (in press)"), entries[1].getField(StandardField.YEAR));
        assertEquals(2, server.pull(0).updates().getFirst().version());
    }

    @Test
    void mergedEntryOfResolvedConflictReachesBothClients() throws Exception {
        BibEntry[] entries = shareExampleEntry();
        entries[0].setField(StandardField.YEAR, "2001");
        synchronizerA.synchronize();
        entries[1].setField(StandardField.YEAR, "2016 (in press)");
        synchronizerB.synchronize();

        // What SharedDatabaseUIManager does with the result of the merge dialog
        BibEntry sharedBibEntry = eventListenerB.getUpdateRefusedEvent().sharedBibEntry();
        BibEntry mergedBibEntry = new BibEntry(sharedBibEntry).withField(StandardField.YEAR, "2001 (in press)");
        mergedBibEntry.getSharedBibEntryData().setSharedId(sharedBibEntry.getSharedBibEntryData().getSharedIdAsString());
        mergedBibEntry.getSharedBibEntryData().setVersion(sharedBibEntry.getSharedBibEntryData().getVersion());
        synchronizerB.synchronizeSharedEntry(mergedBibEntry);
        synchronizerB.synchronize();
        synchronizerA.synchronize();

        assertEquals(Optional.of("2001 (in press)"), entries[1].getField(StandardField.YEAR));
        assertEquals(Optional.of("2001 (in press)"), entries[0].getField(StandardField.YEAR));
        assertEquals(3, entries[0].getSharedBibEntryData().getVersion());
        assertEquals(entries[0].getSharedBibEntryData(), entries[1].getSharedBibEntryData());
    }

    @Test
    void sameChangeOnBothSidesIsNoConflict() throws Exception {
        BibEntry[] entries = shareExampleEntry();

        entries[0].setField(StandardField.YEAR, "2001");
        synchronizerA.synchronize();
        entries[1].setField(StandardField.YEAR, "2001");
        synchronizerB.synchronize();

        assertNull(eventListenerB.getUpdateRefusedEvent());
        assertEquals(entries[0].getSharedBibEntryData(), entries[1].getSharedBibEntryData());
    }

    @Test
    void changeOfEntryDeletedOnTheServerIsKeptAsNewEntry() throws Exception {
        BibEntry[] entries = shareExampleEntry();
        String id = entries[0].getSharedBibEntryData().getSharedIdAsString();

        clientContextA.getDatabase().removeEntry(entries[0]);
        synchronizerA.synchronize();
        entries[1].setField(StandardField.YEAR, "2016");
        synchronizerB.synchronize();
        synchronizerA.synchronize();

        assertNull(eventListenerB.getSharedEntriesNotPresentEvent());
        assertEquals(List.of(entries[1]), clientContextB.getDatabase().getEntries());
        assertEquals(clientContextB.getDatabase().getEntries(), clientContextA.getDatabase().getEntries());
        assertEquals(1, entries[1].getSharedBibEntryData().getVersion());
        assertNotEquals(id, entries[1].getSharedBibEntryData().getSharedIdAsString());
    }

    @Test
    void deletionOfEntryChangedOnTheServerBringsItBack() throws Exception {
        BibEntry[] entries = shareExampleEntry();

        entries[0].setField(StandardField.YEAR, "2001");
        synchronizerA.synchronize();
        clientContextB.getDatabase().removeEntry(entries[1]);
        synchronizerB.synchronize();
        synchronizerA.synchronize();

        // The collaborator does not lose their work
        assertEquals(List.of(entries[0]), clientContextA.getDatabase().getEntries());
        assertEquals(clientContextA.getDatabase().getEntries(), clientContextB.getDatabase().getEntries());
    }

    @Test
    void libraryExistingOnBothSidesIsNotDuplicated() throws Exception {
        clientContextA.getDatabase().insertEntries(getBibEntryExample(1), getBibEntryExample(2));
        clientContextB.getDatabase().insertEntries(getBibEntryExample(1), getBibEntryExample(2));

        synchronizerA.synchronize();
        synchronizerB.synchronize();
        synchronizerA.synchronize();

        assertEquals(2, clientContextA.getDatabase().getEntryCount());
        assertEquals(2, clientContextB.getDatabase().getEntryCount());
        assertEquals(2, server.pull(0).updates().size());
    }

    @Test
    void otherServerStateIsRefused() throws Exception {
        shareExampleEntry();
        JabDriveSynchronizer synchronizerToOtherServer = new JabDriveSynchronizer(clientContextA, new SyncState(codec), codec);

        assertThrows(IOException.class, synchronizerToOtherServer::synchronize);
    }

    // [utest->req~jabdrive.idempotent-push~1]
    @Test
    void lostAnswerOfPushDoesNotDuplicateEntry() throws Exception {
        JabDrive lossyConnection = new JabDrive() {
            private boolean loseAnswer = true;

            @Override
            public Changes pull(long since) {
                return server.pull(since);
            }

            @Override
            public PushResult push(List<EntryUpdate> updates) throws IOException {
                PushResult result = server.push(updates);
                if (loseAnswer) {
                    loseAnswer = false;
                    throw new IOException("Answer lost");
                }
                return result;
            }
        };
        JabDriveSynchronizer synchronizer = new JabDriveSynchronizer(clientContextA, lossyConnection, codec);
        clientContextA.getDatabase().insertEntry(getBibEntryExample(1));

        assertThrows(IOException.class, synchronizer::synchronize);
        assertTrue(clientContextA.getMetaData().getUnknownMetaData().containsKey(JabDriveSynchronizer.META_DATA_KEY));
        synchronizer.synchronize();
        synchronizerB.synchronize();

        assertEquals(1, server.pull(0).updates().size());
        assertEquals(clientContextA.getDatabase().getEntries(), clientContextB.getDatabase().getEntries());
    }

    /// A library synchronized through PostgreSQL before: the ids of the SQL rows are not taken for ids of this server
    // [utest->adr~use-cuid2-for-entry-ids~1]
    // [utest->req~jabdrive.sql-compatibility~1]
    @Test
    void idOfSqlSynchronizationIsReplaced() throws Exception {
        BibEntry bibEntryOfClientA = getBibEntryExample(1);
        bibEntryOfClientA.getSharedBibEntryData().setSharedId(17);
        bibEntryOfClientA.getSharedBibEntryData().setVersion(5);
        clientContextA.getDatabase().insertEntry(bibEntryOfClientA);

        synchronizerA.synchronize();
        synchronizerB.synchronize();

        assertEquals(-1, bibEntryOfClientA.getSharedBibEntryData().getSharedIdAsInt());
        assertEquals(1, bibEntryOfClientA.getSharedBibEntryData().getVersion());
        assertEquals(clientContextA.getDatabase().getEntries(), clientContextB.getDatabase().getEntries());
        assertEquals(1, server.pull(0).updates().size());
    }

    /// Writes the library as `.bib` file and reads it again - the entries come back without their ids
    private BibDatabaseContext saveAndLoad(BibDatabaseContext context) throws IOException {
        StringWriter bib = new StringWriter();
        new BibDatabaseWriter(
                new BibWriter(bib, "\n"),
                new SelfContainedSaveConfiguration(SaveOrder.getDefaultSaveOrder(), false, BibDatabaseWriter.SaveType.WITH_JABREF_META_DATA, false),
                new FieldPreferences(true, List.of(), List.of()),
                mock(CitationKeyPatternPreferences.class, Answers.RETURNS_DEEP_STUBS),
                new BibEntryTypesManager())
                .writeDatabase(context);
        ImportFormatPreferences importFormatPreferences = mock(ImportFormatPreferences.class, Answers.RETURNS_DEEP_STUBS);
        when(importFormatPreferences.bibEntryPreferences().getKeywordSeparator()).thenReturn(',');
        return new BibtexParser(importFormatPreferences).parse(Reader.of(bib.toString())).getDatabaseContext();
    }

    @Test
    void synchronizationStateSurvivesSavingAndLoading() throws Exception {
        // Marked as changed, because an entry made by the builder has no serialization to write otherwise
        BibEntry unchanged = getBibEntryExample(1).withCitationKey("DBLP:conf/fccm/Wirthlin94").withChanged(true);
        BibEntry changedLater = getBibEntryExample(2);
        BibEntry deletedLater = getBibEntryExample(3);
        clientContextA.getDatabase().insertEntries(unchanged, changedLater, deletedLater);
        synchronizerA.synchronize();
        long checkpoint = server.pull(0).checkpoint();
        String idOfChanged = changedLater.getSharedBibEntryData().getSharedIdAsString();
        String idOfDeleted = deletedLater.getSharedBibEntryData().getSharedIdAsString();

        // Changed while JabRef is closed
        changedLater.setField(StandardField.YEAR, "2026");
        clientContextA.getDatabase().removeEntry(deletedLater);
        BibDatabaseContext loaded = saveAndLoad(clientContextA);
        new JabDriveSynchronizer(loaded, server, codec).synchronize();

        // One new version and one tombstone - nothing is pushed as new entry
        assertEquals(checkpoint + 2, server.pull(0).checkpoint());
        assertEquals(List.of(
                        new EntryUpdate(idOfChanged, 2, EntryCodec.hash(changedLater), codec.toBibtex(changedLater, loaded.getMode())),
                        new EntryUpdate(idOfDeleted, 2, "", null)),
                server.pull(checkpoint).updates());
        synchronizerB.synchronize();
        assertEquals(loaded.getDatabase().getEntries(), clientContextB.getDatabase().getEntries());
    }
}
