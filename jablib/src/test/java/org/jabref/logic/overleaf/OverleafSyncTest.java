package org.jabref.logic.overleaf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiConsumer;

import org.jabref.model.util.DummyFileUpdateMonitor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// [utest->req~overleaf.synchronize~1]
class OverleafSyncTest {

    private static final String DOCUMENT_ID = "doc";
    private static final String ENTRY_A = "@article{a,\n  title = {A},\n}\n";
    private static final String ENTRY_B = "\n@article{b,\n  title = {B},\n}\n";
    private static final String ENTRY_C = "\n@article{c,\n  title = {C},\n}\n";

    /// The document as the server holds it
    private final StringBuilder document = new StringBuilder(ENTRY_A);
    private int version = 1;
    private BiConsumer<String, JsonNode> serverEvents = (_, _) -> {
    };

    private Path file;
    private OverleafSync sync;

    /// Answers `joinDoc` and `applyOtUpdate` like the real-time service of Overleaf
    private final OverleafSocket socket = new OverleafSocket((_, _) -> {
    }) {
        @Override
        JsonNode awaitProject() {
            return MAPPER.readTree("""
                    {"rootFolder": [{"docs": [{"_id": "doc", "name": "references.bib"}], "folders": []}]}
                    """);
        }

        @Override
        public synchronized JsonNode call(String name, Object... arguments) throws IOException {
            return switch (name) {
                case "joinDoc" -> {
                    ArrayNode lines = MAPPER.createArrayNode();
                    List.of(document.toString().split("\n", -1)).forEach(lines::add);
                    yield MAPPER.createArrayNode().add(lines).add(version);
                }
                case "applyOtUpdate" -> {
                    ObjectNode update = (ObjectNode) arguments[1];
                    assertEquals(version, update.path("v").asInt());
                    for (JsonNode component : update.path("op")) {
                        int position = component.path("p").asInt();
                        if (component.has("d")) {
                            String deleted = component.path("d").asString();
                            assertEquals(deleted, document.substring(position, position + deleted.length()));
                            document.delete(position, position + deleted.length());
                        } else {
                            document.insert(position, component.path("i").asString());
                        }
                    }
                    version++;
                    serverEvents.accept("otUpdateApplied", MAPPER.createArrayNode().add(MAPPER.createObjectNode().put("doc", DOCUMENT_ID).put("v", version)));
                    yield MAPPER.createArrayNode();
                }
                default ->
                        throw new IOException("Unexpected call " + name);
            };
        }
    };

    @BeforeEach
    void setUp(@TempDir Path directory) throws IOException {
        file = directory.resolve("library.bib");
        Files.writeString(file, ENTRY_A);

        OverleafClient client = mock(OverleafClient.class);
        when(client.open(any(), any())).thenAnswer(invocation -> {
            serverEvents = invocation.getArgument(1);
            return socket;
        });
        sync = new OverleafSync(client, new OverleafProject("project", "Project"), file, StandardCharsets.UTF_8, new DummyFileUpdateMonitor(), _ -> {
        });
    }

    @AfterEach
    void tearDown() {
        sync.close();
    }

    private synchronized void collaboratorAppends(String text) {
        synchronized (socket) {
            document.append(text);
            version++;
        }
        serverEvents.accept("otUpdateApplied", OverleafSocket.MAPPER.createArrayNode()
                                                                    .add(OverleafSocket.MAPPER.createObjectNode().put("doc", DOCUMENT_ID).put("v", version).put("op", "not read")));
    }

    private String documentText() {
        synchronized (socket) {
            return document.toString();
        }
    }

    private void awaitBothSides(String expected) throws IOException, InterruptedException {
        for (int attempt = 0; attempt < 100 && !(expected.equals(documentText()) && expected.equals(Files.readString(file))); attempt++) {
            Thread.sleep(100);
        }
        assertEquals(expected, documentText());
        assertEquals(expected, Files.readString(file));
    }

    @Test
    void projectOffersItsBibliography() throws IOException {
        assertEquals(List.of(new OverleafDocument(DOCUMENT_ID, "references.bib")), sync.connect());
    }

    @Test
    void startWithOverleafVersionReplacesTheFile() throws IOException, InterruptedException {
        Files.writeString(file, ENTRY_B);

        assertTrue(sync.join(sync.connect().getFirst()));
        sync.start(OverleafSync.Start.USE_OVERLEAF);

        awaitBothSides(ENTRY_A);
    }

    @Test
    void startWithOverleafVersionTakesChangesMadeWhileChoosing() throws IOException, InterruptedException {
        Files.writeString(file, ENTRY_B);

        assertTrue(sync.join(sync.connect().getFirst()));
        collaboratorAppends(ENTRY_C);
        sync.start(OverleafSync.Start.USE_OVERLEAF);

        awaitBothSides(ENTRY_A + ENTRY_C);
    }

    @Test
    void startWithLibraryVersionReplacesTheDocument() throws IOException, InterruptedException {
        Files.writeString(file, ENTRY_B);

        assertTrue(sync.join(sync.connect().getFirst()));
        sync.start(OverleafSync.Start.USE_LIBRARY);

        awaitBothSides(ENTRY_B);
    }

    @Test
    void savedChangeIsSentToOverleaf() throws IOException, InterruptedException {
        sync.join(sync.connect().getFirst());
        sync.start(OverleafSync.Start.USE_OVERLEAF);

        Files.writeString(file, ENTRY_A + ENTRY_B);
        sync.fileUpdated();

        awaitBothSides(ENTRY_A + ENTRY_B);
    }

    @Test
    void changeOfCollaboratorIsWrittenToTheFile() throws IOException, InterruptedException {
        sync.join(sync.connect().getFirst());
        sync.start(OverleafSync.Start.USE_OVERLEAF);

        collaboratorAppends(ENTRY_B);

        awaitBothSides(ENTRY_A + ENTRY_B);
    }

    @Test
    void saveDoesNotCutTheWaitForACollaboratorShort() throws IOException, InterruptedException {
        sync.join(sync.connect().getFirst());
        sync.start(OverleafSync.Start.USE_OVERLEAF);

        collaboratorAppends(ENTRY_B);
        sync.fileUpdated();
        Thread.sleep(1500);

        assertEquals(ENTRY_A, Files.readString(file));
        awaitBothSides(ENTRY_A + ENTRY_B);
    }

    @Test
    void changesOfBothSidesAreKept() throws IOException, InterruptedException {
        sync.join(sync.connect().getFirst());
        sync.start(OverleafSync.Start.USE_OVERLEAF);

        Files.writeString(file, ENTRY_A.replace("{A}", "{A, saved in JabRef}"));
        collaboratorAppends(ENTRY_B);
        sync.fileUpdated();

        awaitBothSides(ENTRY_A.replace("{A}", "{A, saved in JabRef}") + ENTRY_B);
    }
}
