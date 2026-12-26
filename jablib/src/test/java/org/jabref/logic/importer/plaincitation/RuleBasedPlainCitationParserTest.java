package org.jabref.logic.importer.plaincitation;

import java.util.Optional;
import java.util.stream.Stream;

import org.jabref.logic.database.DuplicateCheck;
import org.jabref.model.database.BibDatabaseMode;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.BibEntryTypesManager;
import org.jabref.model.entry.field.StandardField;
import org.jabref.model.entry.types.StandardEntryType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleBasedPlainCitationParserTest {

    private final RuleBasedPlainCitationParser parser = new RuleBasedPlainCitationParser();

    static Stream<Arguments> parsePlainCitation() {
        return Stream.of(
                Arguments.of(
                        "Vendome C, Bavota G, Di Penta M, Linares-Vásquez M, German DM, Poshyvanyk D (2017) License usage and changes: A large-scale study on GitHub. Empirical Software Engineering 22(3):1537–1577. https://doi.org/10.1007/s10664-016-9438-4",
                        new BibEntry(StandardEntryType.Article)
                                .withField(StandardField.AUTHOR, "Vendome, C. and Bavota, G. and Di Penta, M. and Linares-Vásquez, M. and German, D. M. and Poshyvanyk, D.")
                                .withField(StandardField.TITLE, "License usage and changes: A large-scale study on GitHub")
                                .withField(StandardField.JOURNAL, "Empirical Software Engineering")
                                .withField(StandardField.YEAR, "2017")
                                .withField(StandardField.VOLUME, "22")
                                .withField(StandardField.NUMBER, "3")
                                .withField(StandardField.PAGES, "1537--1577")
                                .withField(StandardField.DOI, "10.1007/s10664-016-9438-4")),
                Arguments.of(
                        "Smith, J. and Doe, A. (2020). A study of things. Journal of Stuff, 5(2), 10-20.",
                        new BibEntry(StandardEntryType.Article)
                                .withField(StandardField.AUTHOR, "Smith, J. and Doe, A.")
                                .withField(StandardField.TITLE, "A study of things")
                                .withField(StandardField.JOURNAL, "Journal of Stuff")
                                .withField(StandardField.YEAR, "2020")
                                .withField(StandardField.VOLUME, "5")
                                .withField(StandardField.NUMBER, "2")
                                .withField(StandardField.PAGES, "10--20")),
                Arguments.of(
                        "N. Kano, N. Seraku, F. Takahashi, and S. Tsuji, \"Attractive Quality and Must-Be Quality,\" Journal of the Japanese Society for Quality Control, vol. 41, pp. 39-48, 1984.",
                        new BibEntry(StandardEntryType.Article)
                                .withField(StandardField.AUTHOR, "N. Kano and N. Seraku and F. Takahashi and S. Tsuji")
                                .withField(StandardField.TITLE, "Attractive Quality and Must-Be Quality")
                                .withField(StandardField.JOURNAL, "Journal of the Japanese Society for Quality Control")
                                .withField(StandardField.YEAR, "1984")
                                .withField(StandardField.VOLUME, "41")
                                .withField(StandardField.PAGES, "39-48")),
                Arguments.of(
                        "[10] S. Serbout and C. Pautasso, “How are web apis versioned in practice? a large-scale empirical study,” Journal of Web Engineering, vol. 23, no. 4, pp. 465–506, 2024.",
                        new BibEntry(StandardEntryType.Article)
                                .withField(StandardField.AUTHOR, "S. Serbout and C. Pautasso")
                                .withField(StandardField.TITLE, "How are web apis versioned in practice? a large-scale empirical study")
                                .withField(StandardField.JOURNAL, "Journal of Web Engineering")
                                .withField(StandardField.YEAR, "2024")
                                .withField(StandardField.VOLUME, "23")
                                .withField(StandardField.NUMBER, "4")
                                .withField(StandardField.PAGES, "465-506")),
                Arguments.of(
                        "A. Decan and T. Mens, “Lost in zero space - an empirical comparison of 0.y.z releases in software package distributions,” Science of Computer Programming, vol. 208, p. 102656, 2021.",
                        new BibEntry(StandardEntryType.Article)
                                .withField(StandardField.AUTHOR, "A. Decan and T. Mens")
                                .withField(StandardField.TITLE, "Lost in zero space - an empirical comparison of 0.y.z releases in software package distributions")
                                .withField(StandardField.JOURNAL, "Science of Computer Programming")
                                .withField(StandardField.YEAR, "2021")
                                .withField(StandardField.VOLUME, "208")
                                .withField(StandardField.PAGES, "102656")),
                Arguments.of(
                        "[21] D. Pinckney, F. Cassano, A. Guha, and J. Bell, “A large scale analysis of semantic versioning in npm,” in 2023 IEEE/ACM 20th International Conference on Mining Software Repositories (MSR), 2023, pp. 485–497.",
                        new BibEntry(StandardEntryType.InProceedings)
                                .withField(StandardField.AUTHOR, "D. Pinckney and F. Cassano and A. Guha and J. Bell")
                                .withField(StandardField.TITLE, "A large scale analysis of semantic versioning in npm")
                                .withField(StandardField.BOOKTITLE, "2023 IEEE/ACM 20th International Conference on Mining Software Repositories (MSR)")
                                .withField(StandardField.YEAR, "2023")
                                .withField(StandardField.PAGES, "485-497")),
                Arguments.of(
                        "[5] A. Decan and T. Mens, “What do package dependencies tell us about semantic versioning?” IEEE Transactions on Software Engineering, vol. 47, no. 6, pp. 1226–1240, 2021.",
                        new BibEntry(StandardEntryType.Article)
                                .withField(StandardField.AUTHOR, "A. Decan and T. Mens")
                                .withField(StandardField.TITLE, "What do package dependencies tell us about semantic versioning?")
                                .withField(StandardField.JOURNAL, "IEEE Transactions on Software Engineering")
                                .withField(StandardField.YEAR, "2021")
                                .withField(StandardField.VOLUME, "47")
                                .withField(StandardField.NUMBER, "6")
                                .withField(StandardField.PAGES, "1226-1240")),
                Arguments.of(
                        "[6] J. Doe and J. Smith, \"Mind the gap!\" in Proceedings of the Example Conference, 2020, pp. 1-10.",
                        new BibEntry(StandardEntryType.InProceedings)
                                .withField(StandardField.AUTHOR, "J. Doe and J. Smith")
                                .withField(StandardField.TITLE, "Mind the gap!")
                                .withField(StandardField.BOOKTITLE, "Proceedings of the Example Conference")
                                .withField(StandardField.YEAR, "2020")
                                .withField(StandardField.PAGES, "1-10")),
                Arguments.of(
                        "“Is semantic versioning used?” Journal of Examples, vol. 3, 2019.",
                        new BibEntry(StandardEntryType.Article)
                                .withField(StandardField.TITLE, "Is semantic versioning used?")
                                .withField(StandardField.JOURNAL, "Journal of Examples")
                                .withField(StandardField.YEAR, "2019")
                                .withField(StandardField.VOLUME, "3"))
        );
    }

    @ParameterizedTest
    @MethodSource
    void parsePlainCitation(String citation, BibEntry expected) {
        BibEntry actual = parser.parsePlainCitation(citation).orElseThrow();
        // The comment keeps the unparsed remainder; only internal placeholders must not leak into it
        assertFalse(actual.getField(StandardField.COMMENT).orElse("").contains("_tag]"));
        actual.clearField(StandardField.COMMENT);
        assertEquals(expected, actual);
    }

    @Test
    void ieeeCitationIsDuplicateOfLibraryEntry() {
        BibEntry libraryEntry = new BibEntry(StandardEntryType.Article)
                .withField(StandardField.AUTHOR, "Kano, N. and Seraku, N. and Takahashi, F. and Tsuji, S.")
                .withField(StandardField.JOURNAL, "Journal of the Japanese Society for Quality Control")
                .withField(StandardField.TITLE, "Attractive Quality and Must-Be Quality")
                .withField(StandardField.YEAR, "1984")
                .withField(StandardField.PAGES, "39--48")
                .withField(StandardField.VOLUME, "41");
        BibEntry parsed = parser.parsePlainCitation("[1] N. Kano, N. Seraku, F. Takahashi, and S. Tsuji, “Attractive Quality and Must-Be Quality,” Journal of the Japanese Society for Quality Control, vol. 41, pp. 39–48, 1984.").orElseThrow();
        assertTrue(new DuplicateCheck(new BibEntryTypesManager()).isDuplicate(parsed, libraryEntry, BibDatabaseMode.BIBTEX));
    }

    @Test
    void yearInTitleDoesNotReplacePublicationYear() {
        BibEntry entry = parser.parsePlainCitation("Doe, J. 2023. Effects of treatment (2019) outcomes. Journal of Medicine 10(2):1-5.").orElseThrow();
        assertEquals(Optional.of("2023"), entry.getField(StandardField.YEAR));
    }

    @Test
    void numbersInTitleDoNotBecomeVolume() {
        BibEntry entry = parser.parsePlainCitation("Doe, J. (2020). Results from 2(3) experiments on 10-20 subjects. Journal of Testing, 5(2), 110-120.").orElseThrow();
        assertEquals(Optional.of("5"), entry.getField(StandardField.VOLUME));
        assertEquals(Optional.of("2"), entry.getField(StandardField.NUMBER));
        assertEquals(Optional.of("110--120"), entry.getField(StandardField.PAGES));
    }

    @Test
    void noLowerCaseLetterIsTakenForAnInitial() {
        BibEntry entry = parser.parsePlainCitation("Doe J (2017) Studying GitHub. Empirical Software Engineering 22(3):1537–1577.").orElseThrow();
        assertEquals(Optional.of("Doe, J."), entry.getField(StandardField.AUTHOR));
    }
}
