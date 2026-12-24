package org.jabref.logic.integrity;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.jabref.logic.l10n.Localization;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.field.StandardField;
import org.jabref.model.entry.identifier.DOI;
import org.jabref.model.entry.types.EntryType;
import org.jabref.model.entry.types.StandardEntryType;

import org.jspecify.annotations.NullMarked;

/// Reports `url` and `urldate` fields that only add "URL: ... (visited on ...)" noise to the bibliography:
/// on papers published in a journal, proceedings or collection, and on any entry whose URL just points to its DOI.
@NullMarked
public class RedundantUrlChecker implements EntryChecker {

    private static final Set<EntryType> PUBLISHED_PART_TYPES = Set.of(
            StandardEntryType.Article,
            StandardEntryType.Conference,
            StandardEntryType.InCollection,
            StandardEntryType.InProceedings);

    @Override
    // [impl->req~integrity.redundant-url~1]
    public List<IntegrityMessage> check(BibEntry entry) {
        if (PUBLISHED_PART_TYPES.contains(entry.getType())) {
            List<IntegrityMessage> messages = new ArrayList<>(2);
            if (entry.hasField(StandardField.URL)) {
                messages.add(new IntegrityMessage(Localization.lang("URL is not needed for a published paper"), entry, StandardField.URL));
            }
            if (entry.hasField(StandardField.URLDATE)) {
                messages.add(new IntegrityMessage(Localization.lang("visit date is not needed for a published paper"), entry, StandardField.URLDATE));
            }
            return messages;
        }

        Optional<DOI> doi = entry.getField(StandardField.DOI).flatMap(DOI::parse);
        if (doi.isEmpty()) {
            return List.of();
        }

        List<IntegrityMessage> messages = new ArrayList<>(2);
        Optional<String> url = entry.getField(StandardField.URL);
        boolean urlRedundant = url.flatMap(DOI::findInText).equals(doi);
        if (urlRedundant) {
            messages.add(new IntegrityMessage(Localization.lang("URL points to the DOI and can be removed"), entry, StandardField.URL));
        }
        if (entry.hasField(StandardField.URLDATE) && (url.isEmpty() || urlRedundant)) {
            messages.add(new IntegrityMessage(Localization.lang("visit date is not needed for an entry with a DOI"), entry, StandardField.URLDATE));
        }
        return messages;
    }
}
