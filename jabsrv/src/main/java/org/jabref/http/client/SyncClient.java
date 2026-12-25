package org.jabref.http.client;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

import org.jabref.logic.shared.jabdrive.Changes;
import org.jabref.logic.shared.jabdrive.EntryUpdate;
import org.jabref.logic.shared.jabdrive.JabDrive;
import org.jabref.logic.shared.jabdrive.PushResult;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import jakarta.ws.rs.core.UriBuilder;
import org.jspecify.annotations.NullMarked;

/// Talks to the `updates` resource of a library served by JabRef's HTTP server
/// ([org.jabref.http.server.resources.UpdatesResource]).
@NullMarked
public class SyncClient implements JabDrive {

    private final URI updates;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Gson gson = new Gson();

    /// @param library the address of the library, for instance `http://localhost:23119/libraries/demo`
    public SyncClient(URI library) {
        this.updates = UriBuilder.fromUri(library).path("updates").build();
    }

    @Override
    public Changes pull(long since) throws IOException {
        Changes changes = send(HttpRequest.newBuilder(UriBuilder.fromUri(updates).queryParam("since", since).build()).GET(), Changes.class);
        if ((changes.state() == null) || (changes.updates() == null) || changes.updates().contains(null)) {
            throw new IOException("Malformed answer of " + updates);
        }
        return changes;
    }

    @Override
    public PushResult push(List<EntryUpdate> updates) throws IOException {
        PushResult result = send(HttpRequest.newBuilder(this.updates)
                                            .header("Content-Type", "application/json")
                                            .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(updates))), PushResult.class);
        if ((result.accepted() == null) || (result.rejected() == null) || result.accepted().contains(null) || result.rejected().contains(null)) {
            throw new IOException("Malformed answer of " + this.updates);
        }
        return result;
    }

    private <T> T send(HttpRequest.Builder request, Class<T> type) throws IOException {
        HttpResponse<String> response;
        try {
            response = httpClient.send(request.header("Accept", "application/json").timeout(Duration.ofMinutes(1)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        if (response.statusCode() != 200) {
            throw new IOException(updates + " answered with status " + response.statusCode());
        }
        try {
            T result = gson.fromJson(response.body(), type);
            if (result == null) {
                throw new IOException("Empty answer of " + updates);
            }
            return result;
        } catch (JsonParseException e) {
            throw new IOException("Malformed answer of " + updates, e);
        }
    }
}
