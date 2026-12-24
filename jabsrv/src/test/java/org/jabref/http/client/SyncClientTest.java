package org.jabref.http.client;

import java.util.List;
import java.util.Optional;

import org.jabref.http.server.ServerTest;
import org.jabref.http.server.TestBibFile;
import org.jabref.http.server.resources.UpdatesResource;
import org.jabref.logic.bibtex.FieldPreferences;
import org.jabref.logic.importer.ImportFormatPreferences;
import org.jabref.logic.shared.event.SharedEntriesNotPresentEvent;
import org.jabref.logic.shared.event.UpdateRefusedEvent;
import org.jabref.logic.shared.jabdrive.EntryCodec;
import org.jabref.logic.shared.jabdrive.JabDriveSynchronizer;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.BibEntryTypesManager;
import org.jabref.model.entry.field.StandardField;

import com.google.common.eventbus.Subscribe;
import jakarta.ws.rs.core.Application;
import org.glassfish.jersey.server.ResourceConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/// Two clients synchronizing with one HTTP server - the JabDrive counterpart of
/// `org.jabref.logic.shared.SynchronizationSimulatorTest`.
class SyncClientTest extends ServerTest {

    /// Like `org.jabref.logic.shared.SynchronizationEventListenerTest`
    public static class EventListener {
        private SharedEntriesNotPresentEvent sharedEntriesNotPresentEvent;
        private UpdateRefusedEvent updateRefusedEvent;

        @Subscribe
        public void listen(SharedEntriesNotPresentEvent event) {
            this.sharedEntriesNotPresentEvent = event;
        }

        @Subscribe
        public void listen(UpdateRefusedEvent event) {
            this.updateRefusedEvent = event;
        }
    }

    private BibDatabaseContext clientContextA;
    private BibDatabaseContext clientContextB;
    private JabDriveSynchronizer synchronizerA;
    private JabDriveSynchronizer synchronizerB;
    private EventListener eventListenerB;

    @Override
    protected Application configure() {
        ResourceConfig resourceConfig = new ResourceConfig(UpdatesResource.class);
        addGuiBridgeToResourceConfig(resourceConfig);
        addPreferencesToResourceConfig(resourceConfig);
        addGsonToResourceConfig(resourceConfig);
        addEntryTypesManagerToResourceConfig(resourceConfig);
        addSyncStatesToResourceConfig(resourceConfig);
        return resourceConfig.getApplication();
    }

    @BeforeEach
    void connectClients() throws Exception {
        ImportFormatPreferences importFormatPreferences = mock(ImportFormatPreferences.class, Answers.RETURNS_DEEP_STUBS);
        when(importFormatPreferences.bibEntryPreferences().getKeywordSeparator()).thenReturn(',');
        when(importFormatPreferences.fieldPreferences()).thenReturn(new FieldPreferences(false, List.of(), List.of()));
        EntryCodec codec = new EntryCodec(importFormatPreferences, new BibEntryTypesManager());

        clientContextA = new BibDatabaseContext();
        synchronizerA = new JabDriveSynchronizer(clientContextA, new SyncClient(getBaseUri().resolve("libraries/" + TestBibFile.GENERAL_SERVER_TEST.id)), codec);
        // Another client (typically on another machine) - with a slash at the end of the address
        clientContextB = new BibDatabaseContext();
        synchronizerB = new JabDriveSynchronizer(clientContextB, new SyncClient(getBaseUri().resolve("libraries/" + TestBibFile.GENERAL_SERVER_TEST.id + "/")), codec);
        eventListenerB = new EventListener();
        synchronizerB.registerListener(eventListenerB);

        synchronizerA.synchronize();
        synchronizerB.synchronize();
    }

    private static BibEntry entryWithKey(BibDatabaseContext context, String citationKey) {
        return context.getDatabase().getEntryByCitationKey(citationKey).orElseThrow();
    }

    @Test
    void clientsStartWithTheServedLibrary() {
        assertEquals(3, clientContextA.getDatabase().getEntryCount());
        assertEquals(clientContextA.getDatabase().getEntries(), clientContextB.getDatabase().getEntries());
    }

    @Test
    void simulateEntryInsertionChangeAndRemoval() throws Exception {
        BibEntry bibEntryOfClientA = new BibEntry().withCitationKey("new").withField(StandardField.TITLE, "{T}itle with \"quotes\" and ümlauts");
        clientContextA.getDatabase().insertEntry(bibEntryOfClientA);
        synchronizerA.synchronize();
        synchronizerB.synchronize();
        BibEntry bibEntryOfClientB = entryWithKey(clientContextB, "new");
        assertEquals(bibEntryOfClientA, bibEntryOfClientB);
        assertEquals(bibEntryOfClientA.getSharedBibEntryData(), bibEntryOfClientB.getSharedBibEntryData());

        bibEntryOfClientB.setField(StandardField.YEAR, "2026");
        synchronizerB.synchronize();
        synchronizerA.synchronize();
        assertEquals(Optional.of("2026"), bibEntryOfClientA.getField(StandardField.YEAR));
        assertEquals(2, bibEntryOfClientA.getSharedBibEntryData().getVersion());

        clientContextA.getDatabase().removeEntry(bibEntryOfClientA);
        synchronizerA.synchronize();
        synchronizerB.synchronize();
        assertEquals(3, clientContextB.getDatabase().getEntryCount());
        assertEquals(List.of(bibEntryOfClientB), eventListenerB.sharedEntriesNotPresentEvent.bibEntries());
        assertNull(eventListenerB.updateRefusedEvent);
    }

    @Test
    void simulateEntryChangeConflicts() throws Exception {
        BibEntry bibEntryOfClientA = entryWithKey(clientContextA, "Author2023test");
        BibEntry bibEntryOfClientB = entryWithKey(clientContextB, "Author2023test");

        bibEntryOfClientA.setField(StandardField.YEAR, "2001");
        synchronizerA.synchronize();
        bibEntryOfClientB.setField(StandardField.YEAR, "2016 (in press)");
        synchronizerB.synchronize();

        // B cannot update the shared entry, due to optimistic offline lock: a merge dialog pops up
        assertNotNull(eventListenerB.updateRefusedEvent);
        BibEntry sharedBibEntry = eventListenerB.updateRefusedEvent.sharedBibEntry();
        assertEquals(Optional.of("2001"), sharedBibEntry.getField(StandardField.YEAR));
        assertEquals(Optional.of("2016 (in press)"), bibEntryOfClientB.getField(StandardField.YEAR));

        // The user merges
        BibEntry mergedBibEntry = new BibEntry(sharedBibEntry).withField(StandardField.YEAR, "2001 (in press)");
        mergedBibEntry.getSharedBibEntryData().setSharedId(sharedBibEntry.getSharedBibEntryData().getSharedIdAsString());
        mergedBibEntry.getSharedBibEntryData().setVersion(sharedBibEntry.getSharedBibEntryData().getVersion());
        synchronizerB.synchronizeSharedEntry(mergedBibEntry);
        synchronizerA.synchronize();

        assertEquals(Optional.of("2001 (in press)"), bibEntryOfClientA.getField(StandardField.YEAR));
        assertEquals(Optional.of("2001 (in press)"), bibEntryOfClientB.getField(StandardField.YEAR));
        assertEquals(bibEntryOfClientA.getSharedBibEntryData(), bibEntryOfClientB.getSharedBibEntryData());
    }
}
