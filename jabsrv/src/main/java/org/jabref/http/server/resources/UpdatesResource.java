package org.jabref.http.server.resources;

import java.io.IOException;
import java.util.List;

import org.jabref.http.SrvStateManager;
import org.jabref.http.server.services.ServerUtils;
import org.jabref.http.server.services.SyncStates;
import org.jabref.logic.preferences.CliPreferences;
import org.jabref.logic.shared.jabdrive.EntryCodec;
import org.jabref.logic.shared.jabdrive.EntryUpdate;
import org.jabref.logic.shared.jabdrive.SyncState;
import org.jabref.model.database.BibDatabaseContext;
import org.jabref.model.entry.BibEntryTypesManager;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import org.jspecify.annotations.NullMarked;

/// The JabDrive synchronization of a library, see `docs/code-howtos/remote-storage-jabdrive.md`.
///
/// The synchronized state starts with the entries of the served library and is kept apart from it afterwards:
/// neither do pushed changes reach the served library, nor do later changes of the served library reach the clients.
@NullMarked
@Path("libraries/{id}/updates")
public class UpdatesResource {

    @Inject
    CliPreferences preferences;

    @Inject
    SrvStateManager srvStateManager;

    @Inject
    Gson gson;

    @Inject
    BibEntryTypesManager entryTypesManager;

    @Inject
    SyncStates syncStates;

    /// Pull: the entries (and tombstones) changed since the given checkpoint.
    ///
    /// @param since the checkpoint of the client's last pull
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public String pull(@PathParam("id") String id, @QueryParam("since") @DefaultValue("0") String since) throws IOException {
        long checkpoint;
        try {
            // Parsed here: letting Jersey convert the parameter needs reflection, which the native image does not offer
            checkpoint = Long.parseLong(since);
        } catch (NumberFormatException _) {
            throw new BadRequestException("The checkpoint has to be a number.");
        }
        return gson.toJson(getSyncState(id).pull(checkpoint));
    }

    /// Push: takes over the changes that are based on the current version of their entry.
    ///
    /// @param updates JSON list of [EntryUpdate]
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public String push(@PathParam("id") String id, String updates) throws IOException {
        List<EntryUpdate> parsedUpdates;
        try {
            parsedUpdates = gson.fromJson(updates, TypeToken.getParameterized(List.class, EntryUpdate.class).getType());
        } catch (JsonParseException _) {
            throw new BadRequestException("The updates have to be a JSON list.");
        }
        if ((parsedUpdates == null) || parsedUpdates.contains(null)) {
            throw new BadRequestException("The updates have to be a JSON list.");
        }
        try {
            return gson.toJson(getSyncState(id).push(parsedUpdates));
        } catch (IllegalArgumentException _) {
            // The message would echo the request
            throw new BadRequestException("Every update needs an id, and its BibTeX has to be one entry.");
        }
    }

    private SyncState getSyncState(String id) throws IOException {
        BibDatabaseContext context = ServerUtils.getBibDatabaseContext(id, srvStateManager, preferences.getImportFormatPreferences());
        // "current" follows the active library
        return syncStates.get(context.getLibraryId().orElse(id),
                () -> new SyncState(new EntryCodec(preferences.getImportFormatPreferences(), entryTypesManager), context));
    }
}
