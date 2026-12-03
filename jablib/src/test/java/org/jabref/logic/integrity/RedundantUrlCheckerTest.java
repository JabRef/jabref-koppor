package org.jabref.logic.integrity;

import java.util.List;

import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.field.StandardField;
import org.jabref.model.entry.types.StandardEntryType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import static org.junit.jupiter.api.Assertions.assertEquals;

@ResourceLock("Localization.lang")
class RedundantUrlCheckerTest {

    private final RedundantUrlChecker checker = new RedundantUrlChecker();

    @Test
    void urlAndUrldateOfPublishedPaperAreReported() {
        BibEntry entry = new BibEntry(StandardEntryType.InProceedings)
                .withField(StandardField.URL, "https://ceur-ws.org/Vol-1234/paper1.pdf")
                .withField(StandardField.URLDATE, "2026-09-17");
        assertEquals(List.of(
                        new IntegrityMessage("URL is not needed for a published paper", entry, StandardField.URL),
                        new IntegrityMessage("visit date is not needed for a published paper", entry, StandardField.URLDATE)),
                checker.check(entry));
    }

    @Test
    void urlAndUrldatePointingToDoiAreReported() {
        BibEntry entry = new BibEntry(StandardEntryType.Misc)
                .withField(StandardField.DOI, "10.1007/s10270-021-00970-2")
                .withField(StandardField.URL, "https://link.springer.com/10.1007/S10270-021-00970-2")
                .withField(StandardField.URLDATE, "2026-09-17");
        assertEquals(List.of(
                        new IntegrityMessage("URL points to the DOI and can be removed", entry, StandardField.URL),
                        new IntegrityMessage("visit date is not needed for an entry with a DOI", entry, StandardField.URLDATE)),
                checker.check(entry));
    }

    @Test
    void urldateWithoutUrlIsReported() {
        BibEntry entry = new BibEntry(StandardEntryType.Misc)
                .withField(StandardField.DOI, "10.1007/s10270-021-00970-2")
                .withField(StandardField.URLDATE, "2026-09-17");
        assertEquals(List.of(new IntegrityMessage("visit date is not needed for an entry with a DOI", entry, StandardField.URLDATE)), checker.check(entry));
    }

    @Test
    void otherUrlIsAccepted() {
        BibEntry entry = new BibEntry(StandardEntryType.Misc)
                .withField(StandardField.DOI, "10.1007/s10270-021-00970-2")
                .withField(StandardField.URL, "https://github.com/example/artifact")
                .withField(StandardField.URLDATE, "2026-09-17");
        assertEquals(List.of(), checker.check(entry));
    }

    @Test
    void onlineEntryWithoutDoiIsAccepted() {
        BibEntry entry = new BibEntry(StandardEntryType.Online)
                .withField(StandardField.URL, "https://example.org")
                .withField(StandardField.URLDATE, "2026-09-17");
        assertEquals(List.of(), checker.check(entry));
    }
}
