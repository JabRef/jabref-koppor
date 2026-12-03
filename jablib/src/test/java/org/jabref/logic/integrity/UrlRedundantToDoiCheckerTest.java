package org.jabref.logic.integrity;

import java.util.List;

import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.field.StandardField;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import static org.junit.jupiter.api.Assertions.assertEquals;

@ResourceLock("Localization.lang")
class UrlRedundantToDoiCheckerTest {

    private final UrlRedundantToDoiChecker checker = new UrlRedundantToDoiChecker();

    @Test
    void urlAndUrldatePointingToDoiAreReported() {
        BibEntry entry = new BibEntry()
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
        BibEntry entry = new BibEntry()
                .withField(StandardField.DOI, "10.1007/s10270-021-00970-2")
                .withField(StandardField.URLDATE, "2026-09-17");
        assertEquals(List.of(new IntegrityMessage("visit date is not needed for an entry with a DOI", entry, StandardField.URLDATE)), checker.check(entry));
    }

    @Test
    void otherUrlIsAccepted() {
        BibEntry entry = new BibEntry()
                .withField(StandardField.DOI, "10.1007/s10270-021-00970-2")
                .withField(StandardField.URL, "https://github.com/example/artifact")
                .withField(StandardField.URLDATE, "2026-09-17");
        assertEquals(List.of(), checker.check(entry));
    }

    @Test
    void noDoiIsAccepted() {
        BibEntry entry = new BibEntry()
                .withField(StandardField.URL, "https://example.org")
                .withField(StandardField.URLDATE, "2026-09-17");
        assertEquals(List.of(), checker.check(entry));
    }
}
