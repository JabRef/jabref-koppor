package org.jabref.logic.shared;

import java.util.List;

import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.field.StandardField;
import org.jabref.model.entry.types.StandardEntryType;
import org.jabref.support.DatabaseTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import static org.junit.jupiter.api.Assertions.assertEquals;

/// A library that was synchronized with JabDrive is shared through an SQL database afterwards: Its entries carry
/// CUID2s, which are no ids of rows.
@DatabaseTest
@Execution(ExecutionMode.SAME_THREAD)
class JabDriveIdInSharedDatabaseTest {

    private DBMSProcessor dbmsProcessor;
    private ConnectorTest connectorTest;

    @BeforeEach
    void setup() throws Exception {
        connectorTest = new ConnectorTest();
        DBMSConnection dbmsConnection = connectorTest.getTestDBMSConnection();
        dbmsProcessor = new DBMSProcessor(dbmsConnection);
        TestManager.clearTables(dbmsConnection);
        dbmsProcessor.setupSharedDatabase();
    }

    @AfterEach
    void closeDbmsConnection() throws Exception {
        connectorTest.close();
    }

    // [utest->req~jabdrive.sql-compatibility~1]
    @Test
    void entriesWithCuid2AreInsertedAsNewRows() throws Exception {
        BibEntry first = new BibEntry(StandardEntryType.Article).withField(StandardField.TITLE, "first");
        first.getSharedBibEntryData().setSharedId("tz4a98xxat96iws9zmbrgj3a");
        BibEntry second = new BibEntry(StandardEntryType.Article).withField(StandardField.TITLE, "second");
        second.getSharedBibEntryData().setSharedId("pfh0haxfpzowht3oi213cqos");

        dbmsProcessor.insertEntries(List.of(first));
        dbmsProcessor.insertEntries(List.of(second));

        assertEquals(List.of(first, second), dbmsProcessor.getSharedEntries());
        assertEquals(
                dbmsProcessor.getSharedEntries().stream().map(entry -> entry.getSharedBibEntryData().getSharedIdAsString()).toList(),
                List.of(first.getSharedBibEntryData().getSharedIdAsString(), second.getSharedBibEntryData().getSharedIdAsString()));
    }
}
