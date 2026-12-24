package org.jabref.model.entry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class SharedBibEntryDataTest {

    @Test
    void equalsReturnsTrueWhenCompareToIsZero() {
        SharedBibEntryData data1 = new SharedBibEntryData();
        SharedBibEntryData data2 = new SharedBibEntryData();

        assertEquals(0, data1.compareTo(data2));
        assertEquals(data1, data2);
    }

    @Test
    void equalsReturnsFalseWhenSharedIDsDiffer() {
        SharedBibEntryData data1 = new SharedBibEntryData();
        SharedBibEntryData data2 = new SharedBibEntryData();
        data2.setSharedId(42);

        assertNotEquals(data1, data2);
    }

    @Test
    void equalsReturnsFalseWhenVersionsDiffer() {
        SharedBibEntryData data1 = new SharedBibEntryData();
        SharedBibEntryData data2 = new SharedBibEntryData();
        data2.setVersion(2);

        assertNotEquals(data1, data2);
    }

    @Test
    void equalObjectsHaveSameHashCode() {
        SharedBibEntryData data1 = new SharedBibEntryData();
        SharedBibEntryData data2 = new SharedBibEntryData();

        assertEquals(data1, data2);
        assertEquals(data1.hashCode(), data2.hashCode());
    }

    /// An id of the JabDrive synchronization must not be taken for the id of a row of a shared SQL database
    @Test
    void idThatIsNoNumberIsNoSqlId() {
        SharedBibEntryData data = new SharedBibEntryData();
        data.setSharedId("tz4a98xxat96iws9zmbrgj3a");

        assertEquals("tz4a98xxat96iws9zmbrgj3a", data.getSharedIdAsString());
        assertEquals(-1, data.getSharedIdAsInt());
    }

    @Test
    void numericIdIsSqlId() {
        SharedBibEntryData data = new SharedBibEntryData();
        data.setSharedId("42");

        assertEquals(42, data.getSharedIdAsInt());
    }
}
