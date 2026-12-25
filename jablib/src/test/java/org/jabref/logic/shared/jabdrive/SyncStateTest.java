package org.jabref.logic.shared.jabdrive;

import java.util.List;

import org.jabref.logic.bibtex.FieldPreferences;
import org.jabref.logic.importer.ImportFormatPreferences;
import org.jabref.model.database.BibDatabase;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.database.BibDatabaseMode;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.BibEntryTypesManager;
import org.jabref.model.entry.field.StandardField;
import org.jabref.model.entry.types.StandardEntryType;
import org.jabref.model.metadata.MetaData;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SyncStateTest {

    private EntryCodec codec;
    private SyncState syncState;

    static EntryCodec createCodec() {
        ImportFormatPreferences importFormatPreferences = mock(ImportFormatPreferences.class, Answers.RETURNS_DEEP_STUBS);
        when(importFormatPreferences.bibEntryPreferences().getKeywordSeparator()).thenReturn(',');
        when(importFormatPreferences.fieldPreferences()).thenReturn(new FieldPreferences(true, List.of(StandardField.MONTH), List.of()));
        return new EntryCodec(importFormatPreferences, new BibEntryTypesManager());
    }

    @BeforeEach
    void setUp() {
        codec = createCodec();
        syncState = new SyncState(codec);
    }

    private EntryUpdate update(String id, int baseVersion, String citationKey) throws Exception {
        BibEntry entry = new BibEntry(StandardEntryType.Article).withCitationKey(citationKey);
        return new EntryUpdate(id, baseVersion, "", codec.toBibtex(entry, BibDatabaseMode.BIBTEX));
    }

    private static String hashOf(String citationKey) {
        return EntryCodec.hash(new BibEntry(StandardEntryType.Article).withCitationKey(citationKey));
    }

    @Test
    void newEntryGetsVersionOneAndTheServersChecksum() throws Exception {
        PushResult result = syncState.push(List.of(update("e1", 0, "e1.v1")));

        assertEquals(new PushResult(List.of(new HashInfo("e1", 1, hashOf("e1.v1"))), List.of()), result);
    }

    @Test
    void changeBasedOnCurrentVersionIsAccepted() throws Exception {
        syncState.push(List.of(update("e1", 0, "e1.v1")));

        PushResult result = syncState.push(List.of(update("e1", 1, "e1.v2")));

        assertEquals(new PushResult(List.of(new HashInfo("e1", 2, hashOf("e1.v2"))), List.of()), result);
    }

    @Test
    void changeBasedOnOutdatedVersionIsRejectedWithTheCurrentRevision() throws Exception {
        syncState.push(List.of(update("e1", 0, "e1.v1")));
        EntryUpdate second = update("e1", 1, "e1.v2");
        syncState.push(List.of(second));

        PushResult result = syncState.push(List.of(update("e1", 1, "e1.other")));

        assertEquals(new PushResult(List.of(), List.of(new EntryUpdate("e1", 2, hashOf("e1.v2"), second.bibtex()))), result);
    }

    @Test
    void sameContentAgainIsAcceptedWithoutNewVersion() throws Exception {
        syncState.push(List.of(update("e1", 0, "e1.v1")));

        // The answer got lost: the client pushes the entry as new once more
        PushResult result = syncState.push(List.of(update("e1", 0, "e1.v1")));

        assertEquals(new PushResult(List.of(new HashInfo("e1", 1, hashOf("e1.v1"))), List.of()), result);
        assertEquals(1, syncState.pull(0).checkpoint());
    }

    @Test
    void deletionLeavesTombstone() throws Exception {
        syncState.push(List.of(update("e1", 0, "e1.v1")));

        PushResult result = syncState.push(List.of(new EntryUpdate("e1", 1, "", null)));

        assertEquals(new PushResult(List.of(new HashInfo("e1", 2, "")), List.of()), result);
        assertEquals(List.of(new EntryUpdate("e1", 2, "", null)), syncState.pull(1).updates());
    }

    @Test
    void deletionBasedOnOutdatedVersionIsRejected() throws Exception {
        syncState.push(List.of(update("e1", 0, "e1.v1")));
        syncState.push(List.of(update("e1", 1, "e1.v2")));

        PushResult result = syncState.push(List.of(new EntryUpdate("e1", 1, "", null)));

        assertEquals(List.of(), result.accepted());
        assertEquals(2, result.rejected().getFirst().version());
    }

    @Test
    void pullReturnsTheLatestRevisionsSinceTheCheckpoint() throws Exception {
        EntryUpdate e1v1 = update("e1", 0, "e1.v1");
        EntryUpdate e2v1 = update("e2", 0, "e2.v1");
        EntryUpdate e1v2 = update("e1", 1, "e1.v2");
        syncState.push(List.of(e1v1));
        syncState.push(List.of(e2v1));
        syncState.push(List.of(e1v2));

        Changes all = syncState.pull(0);
        assertEquals(3, all.checkpoint());
        assertEquals(List.of(
                        new EntryUpdate("e2", 1, hashOf("e2.v1"), e2v1.bibtex()),
                        new EntryUpdate("e1", 2, hashOf("e1.v2"), e1v2.bibtex())),
                all.updates());

        assertEquals(List.of(new EntryUpdate("e1", 2, hashOf("e1.v2"), e1v2.bibtex())), syncState.pull(2).updates());
        assertEquals(List.of(), syncState.pull(3).updates());
    }

    @Test
    void malformedUpdateStoresNothing() throws Exception {
        List<EntryUpdate> updates = List.of(update("e1", 0, "e1.v1"), new EntryUpdate("e2", 0, "", "no BibTeX"));

        assertThrows(IllegalArgumentException.class, () -> syncState.push(updates));
        assertEquals(List.of(), syncState.pull(0).updates());
    }

    @Test
    void entriesOfTheServedLibraryAreOffered() {
        BibEntry entry = new BibEntry(StandardEntryType.Article).withCitationKey("served");
        BibDatabaseContext context = new BibDatabaseContext(new BibDatabase(List.of(entry)), new MetaData());

        Changes changes = new SyncState(codec, context).pull(0);

        assertEquals(1, changes.checkpoint());
        assertEquals(List.of(1), changes.updates().stream().map(EntryUpdate::version).toList());
        assertEquals(List.of(EntryCodec.hash(entry)), changes.updates().stream().map(EntryUpdate::hash).toList());
    }
}
