package org.jabref.logic.overleaf;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TextMergeTest {

    private static final String BASE = "@article{a,\n  title = {A},\n}\n\n@article{b,\n  title = {B},\n}\n";

    @Test
    void changesOfBothSidesAreKept() {
        String ours = BASE.replace("{A}", "{A local}");
        String theirs = BASE.replace("{B}", "{B remote}") + "\n@article{c,\n}\n";

        assertEquals(theirs.replace("{A}", "{A local}"), TextMerge.merge(BASE, ours, theirs));
    }

    @Test
    void sameChangeOnBothSidesIsNoConflict() {
        String changed = BASE.replace("{A}", "{A changed}");
        String ours = changed.replace("{B}", "{B local}");

        assertEquals(ours, TextMerge.merge(BASE, ours, changed));
    }

    @Test
    void conflictingLineIsTakenFromTheirs() {
        String ours = BASE.replace("{A}", "{A local}").replace("{B}", "{B local}");
        String theirs = BASE.replace("{A}", "{A remote}");

        assertEquals(theirs.replace("{B}", "{B local}"), TextMerge.merge(BASE, ours, theirs));
    }

    @ParameterizedTest
    @CsvSource(textBlock = """
            'a\nb\nc\n', 'a\nB\nc\n'
            'a\nb\nc\n', 'a\nc\n'
            'a\nc\n', 'a\nb\nc\nd'
            'a\nb\nc\nd\ne\n', 'x\nb\nc\ny\nz\ne'
            'a\n', ''
            '', 'ä\n'
            'a\nb', 'a\nb\n'
            """)
    void operationsTurnOneTextIntoTheOther(String from, String to) {
        StringBuilder text = new StringBuilder(from);
        for (Map<String, Object> operation : TextMerge.operations(from, to)) {
            int position = (int) operation.getOrDefault("p", -1);
            if (operation.containsKey("d")) {
                String deleted = (String) operation.getOrDefault("d", "");
                assertEquals(deleted, text.substring(position, position + deleted.length()));
                text.delete(position, position + deleted.length());
            } else {
                text.insert(position, (String) operation.getOrDefault("i", ""));
            }
        }
        assertEquals(to, text.toString());
    }

    @Test
    void onlyChangedLinesAreSent() {
        assertEquals(List.of(Map.of("p", 2, "d", "b\n"), Map.of("p", 2, "i", "B\n")), TextMerge.operations("a\nb\nc\n", "a\nB\nc\n"));
    }
}
