package org.jabref.http.client;

import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.jabref.logic.exporter.BibDatabaseWriter;
import org.jabref.logic.importer.fileformat.BibtexImporter;
import org.jabref.logic.preferences.JabRefCliPreferences;
import org.jabref.logic.shared.event.SharedEntriesNotPresentEvent;
import org.jabref.logic.shared.event.UpdateRefusedEvent;
import org.jabref.logic.shared.jabdrive.EntryCodec;
import org.jabref.logic.shared.jabdrive.JabDriveSynchronizer;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.util.DummyFileUpdateMonitor;

import com.google.common.eventbus.Subscribe;

/// Synchronizes a `.bib` file with a library of a running HTTP server - for trying out the JabDrive synchronization
/// by hand. A conflict is printed, not merged.
///
/// Arguments: the address of the library (`http://localhost:23119/libraries/demo`) and the `.bib` file, which is
/// created if it does not exist.
public class SyncClientDemo {

    @Subscribe
    public void listen(UpdateRefusedEvent event) {
        System.out.println("Conflict - local:" + event.localBibEntry() + "\nConflict - server:" + event.sharedBibEntry());
    }

    @Subscribe
    public void listen(SharedEntriesNotPresentEvent event) {
        System.out.println("Deleted on the server: " + event.bibEntries().size() + " entries");
    }

    public static void main(String[] args) throws Exception {
        URI library = new URI(args[0]);
        Path file = Path.of(args[1]);
        JabRefCliPreferences preferences = JabRefCliPreferences.getInstance();

        BibDatabaseContext context = Files.exists(file)
                                     ? new BibtexImporter(preferences.getImportFormatPreferences(), new DummyFileUpdateMonitor()).importDatabase(file).getDatabaseContext()
                                     : new BibDatabaseContext();
        JabDriveSynchronizer synchronizer = new JabDriveSynchronizer(
                context,
                new SyncClient(library),
                new EntryCodec(preferences.getImportFormatPreferences(), preferences.getCustomEntryTypesRepository()));
        synchronizer.registerListener(new SyncClientDemo());
        synchronizer.synchronize();

        try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            new BibDatabaseWriter(writer, context, preferences).writeDatabase(context);
        }
        System.out.println(context.getDatabase().getEntryCount() + " entries in " + file);
    }
}
