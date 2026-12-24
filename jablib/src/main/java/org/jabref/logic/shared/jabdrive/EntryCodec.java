package org.jabref.logic.shared.jabdrive;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

import org.jabref.logic.bibtex.BibEntryWriter;
import org.jabref.logic.bibtex.FieldWriter;
import org.jabref.logic.exporter.BibWriter;
import org.jabref.logic.importer.ImportFormatPreferences;
import org.jabref.logic.importer.ParseException;
import org.jabref.logic.importer.fileformat.BibtexParser;
import org.jabref.model.database.BibDatabaseMode;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.BibEntryTypesManager;
import org.jabref.model.entry.field.Field;

import org.jspecify.annotations.NullMarked;

/// Converts entries to and from their wire format and computes their checksum.
@NullMarked
public class EntryCodec {

    private final ImportFormatPreferences importFormatPreferences;
    private final BibEntryWriter entryWriter;

    public EntryCodec(ImportFormatPreferences importFormatPreferences, BibEntryTypesManager entryTypesManager) {
        this.importFormatPreferences = importFormatPreferences;
        this.entryWriter = new BibEntryWriter(new FieldWriter(importFormatPreferences.fieldPreferences()), entryTypesManager);
    }

    /// @throws IOException if a field value cannot be written as BibTeX (unbalanced braces, for instance)
    public String toBibtex(BibEntry entry, BibDatabaseMode mode) throws IOException {
        StringWriter result = new StringWriter();
        // Reformatted: the serialization the entry was parsed from may hold more than the entry
        entryWriter.write(entry, new BibWriter(result, "\n"), mode, true);
        return result.toString();
    }

    public BibEntry fromBibtex(String bibtex) throws ParseException {
        return BibtexParser.singleFromString(bibtex, importFormatPreferences)
                           .orElseThrow(() -> new ParseException("No entry found in " + bibtex));
    }

    /// The checksum of the entry's content: type, fields (including the citation key) and the comments before the
    /// entry. It does not depend on how the entry is serialized, and - other than [BibEntry#hashCode()] - it is the same in
    /// every JVM.
    public static String hash(BibEntry entry) {
        Map<String, String> fields = new TreeMap<>();
        for (Map.Entry<Field, String> field : entry.getFieldMap().entrySet()) {
            fields.put(field.getKey().getName(), field.getValue());
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            // Every Java platform has to provide SHA-256
            throw new IllegalStateException(e);
        }
        update(digest, entry.getType().getName());
        fields.forEach((name, value) -> {
            update(digest, name);
            update(digest, value);
        });
        // The blank lines around a comment depend on where the entry stands in the file
        update(digest, entry.getUserComments().strip());
        // 128 bit: this detects changes, it does not protect against forgery
        return HexFormat.of().formatHex(digest.digest(), 0, 16);
    }

    private static void update(MessageDigest digest, String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }
}
