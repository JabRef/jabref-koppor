package org.jabref.logic.overleaf;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OverleafSocketTest {

    @Test
    void eventFrameKeepsColonsOfItsData() {
        assertEquals(new OverleafSocket.Frame('5', "", "{\"name\":\"a:b\"}"), OverleafSocket.Frame.parse("5:::{\"name\":\"a:b\"}"));
    }

    @Test
    void heartbeatFrameHasNoData() {
        assertEquals(new OverleafSocket.Frame('2', "", ""), OverleafSocket.Frame.parse("2::"));
    }

    @Test
    void linesAreUtf8HeldInLatin1() {
        assertEquals("Gödel – ∀", OverleafSocket.decode("GÃ¶del â\u0080\u0093 â\u0088\u0080"));
    }

    @Test
    void bibliographiesAreFoundInSubfolders() {
        String project = """
                {"rootFolder": [{"name": "rootFolder",
                  "docs": [{"_id": "1", "name": "main.tex"}, {"_id": "2", "name": "refs.bib"}],
                  "fileRefs": [{"_id": "9", "name": "linked.bib"}],
                  "folders": [{"name": "lit", "docs": [{"_id": "3", "name": "More.BIB"}], "folders": []}]}]}
                """;

        assertEquals(List.of(new OverleafDocument("2", "refs.bib"), new OverleafDocument("3", "lit/More.BIB")),
                OverleafDocument.bibliographiesOf(OverleafSocket.MAPPER.readTree(project)));
    }
}
