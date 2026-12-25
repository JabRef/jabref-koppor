package org.jabref.http.server;

import java.util.List;

import org.jabref.http.server.resources.UpdatesResource;
import org.jabref.logic.shared.jabdrive.Changes;
import org.jabref.logic.shared.jabdrive.EntryCodec;
import org.jabref.logic.shared.jabdrive.EntryUpdate;
import org.jabref.model.entry.BibEntry;
import org.jabref.model.entry.types.StandardEntryType;

import com.google.gson.Gson;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.glassfish.jersey.server.ResourceConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UpdatesResourceTest extends ServerTest {

    private final String path = "/libraries/" + TestBibFile.GENERAL_SERVER_TEST.id + "/updates";

    @Override
    protected Application configure() {
        ResourceConfig resourceConfig = new ResourceConfig(UpdatesResource.class);
        addGuiBridgeToResourceConfig(resourceConfig);
        addPreferencesToResourceConfig(resourceConfig);
        addGsonToResourceConfig(resourceConfig);
        addEntryTypesManagerToResourceConfig(resourceConfig);
        addSyncStatesToResourceConfig(resourceConfig);
        return resourceConfig.getApplication();
    }

    @Test
    void entriesOfTheServedLibraryAreOffered() {
        Changes changes = new Gson().fromJson(target(path).request().get(String.class), Changes.class);

        assertEquals(3, changes.checkpoint());
        assertEquals(List.of(1, 1, 1), changes.updates().stream().map(EntryUpdate::version).toList());
    }

    @Test
    void nothingChangedSinceTheCheckpoint() {
        Changes changes = new Gson().fromJson(target(path).queryParam("since", 3).request().get(String.class), Changes.class);

        assertEquals(List.of(), changes.updates());
    }

    @Test
    void pushedEntryIsAcceptedAndOffered() {
        String hash = EntryCodec.hash(new BibEntry(StandardEntryType.Misc).withCitationKey("e1.v1"));

        String pushResult = target(path).request().post(Entity.json("""
                [
                  {
                    "id": "e1",
                    "version": 0,
                    "hash": "",
                    "bibtex": "@Misc{e1.v1,\\n}\\n"
                  }
                ]"""), String.class);
        assertEquals("""
                {
                  "accepted": [
                    {
                      "id": "e1",
                      "version": 1,
                      "hash": "%s"
                    }
                  ],
                  "rejected": []
                }""".formatted(hash), pushResult);

        Changes changes = new Gson().fromJson(target(path).queryParam("since", 3).request().get(String.class), Changes.class);
        assertEquals(4, changes.checkpoint());
        assertEquals(List.of(new EntryUpdate("e1", 1, hash, "@Misc{e1.v1,\n}\n")), changes.updates());
    }

    @Test
    void changeBasedOnOutdatedVersionIsRejected() {
        target(path).request().post(Entity.json("""
                [{"id": "e1", "version": 0, "hash": "", "bibtex": "@Misc{e1.v1,\\n}\\n"}]"""), String.class);
        target(path).request().post(Entity.json("""
                [{"id": "e1", "version": 1, "hash": "", "bibtex": "@Misc{e1.v2,\\n}\\n"}]"""), String.class);

        String pushResult = target(path).request().post(Entity.json("""
                [{"id": "e1", "version": 1, "hash": "", "bibtex": "@Misc{e1.other,\\n}\\n"}]"""), String.class);

        assertEquals("""
                {
                  "accepted": [],
                  "rejected": [
                    {
                      "id": "e1",
                      "version": 2,
                      "hash": "%s",
                      "bibtex": "@Misc{e1.v2,\\n}\\n"
                    }
                  ]
                }""".formatted(EntryCodec.hash(new BibEntry(StandardEntryType.Misc).withCitationKey("e1.v2"))), pushResult);
    }

    @Test
    void malformedPushIsRefused() {
        Response noList = target(path).request().post(Entity.json("{}"));
        Response noBibtex = target(path).request().post(Entity.json("""
                [{"id": "e1", "version": 0, "hash": "", "bibtex": "<script>alert(1)</script>"}]"""));
        Response noId = target(path).request().post(Entity.json("""
                [{"version": 0, "bibtex": "@Misc{e1,\\n}\\n"}]"""));

        assertEquals(400, noList.getStatus());
        assertEquals(400, noBibtex.getStatus());
        assertEquals(400, noId.getStatus());
        assertEquals(3, new Gson().fromJson(target(path).request(MediaType.APPLICATION_JSON).get(String.class), Changes.class).checkpoint());
    }

    @Test
    void checkpointThatIsNoNumberIsRefused() {
        assertEquals(400, target(path).queryParam("since", "yesterday").request().get().getStatus());
    }

    @Test
    void unknownLibraryIsNotFound() {
        assertEquals(404, target("/libraries/unknown/updates").request().get().getStatus());
    }
}
