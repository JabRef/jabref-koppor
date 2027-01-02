package org.jabref.http.server.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.Response;
import org.glassfish.jersey.server.ResourceConfig;
import org.jabref.http.server.ServerTest;
import org.jabref.http.server.resources.command.CommandResource;
import org.junit.jupiter.api.Test;

class FocusCommandTest extends ServerTest {

    @Override
    protected Application configure() {
        ResourceConfig resourceConfig = new ResourceConfig(CommandResource.class);
        addGuiBridgeToResourceConfig(resourceConfig);
        addGsonToResourceConfig(resourceConfig);
        return resourceConfig.getApplication();
    }

    @Test
    void focusOnCliShouldReturnServerError() {
        String json = """
            {
              "command": "focus"
            }
            """;
        Response response = target("/commands").request().post(Entity.json(json));
        assertEquals(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), response.getStatus());
        assertEquals("This command is not supported in CLI mode.", response.readEntity(String.class));
    }
}
