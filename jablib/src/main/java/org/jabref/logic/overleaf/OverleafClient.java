package org.jabref.logic.overleaf;

import java.io.IOException;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import org.jabref.logic.l10n.Localization;
import org.jabref.logic.util.URLUtil;
import org.jabref.logic.util.strings.StringUtil;

import org.jsoup.Jsoup;
import org.jspecify.annotations.NullMarked;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/// A session at a self-hosted Overleaf server (Community Edition, Server Pro).
///
/// Not meant for overleaf.com: its [Acceptable Use Policy](https://www.overleaf.com/legal) forbids access "by any
/// means other than our publicly supported interfaces".
///
/// Overleaf has no public API for editing. This client uses the endpoints of Overleaf's own web editor, as found in
/// <https://github.com/overleaf/overleaf> (`services/web` and `services/real-time`).
@NullMarked
public class OverleafClient {

    /// Assumed if only the value is given; the Community Edition calls its cookie `overleaf.sid`
    private static final String DEFAULT_SESSION_COOKIE = "overleaf_session2";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private final URI server;
    private final CookieManager cookies = new CookieManager();
    /// HTTP/1.1 only: on plain HTTP, the offer to upgrade to HTTP/2 reaches the real-time service through Overleaf's
    /// proxy, which answers the socket.io handshake with "502 Bad Gateway" then
    private final HttpClient http = HttpClient.newBuilder()
                                              .version(HttpClient.Version.HTTP_1_1)
                                              .cookieHandler(cookies)
                                              .connectTimeout(TIMEOUT)
                                              .build();

    private OverleafClient(String server) {
        this.server = toUri(server);
    }

    private static URI toUri(String server) {
        String address = server.strip();
        if (!address.contains("://")) {
            address = "https://" + address;
        }
        return URLUtil.createUri(StringUtil.removeStringAtTheEnd(address, "/") + "/");
    }

    /// @return whether the server is the hosted service of Overleaf, to which the terms at <https://www.overleaf.com/legal> apply (they name overleaf.com and sharelatex.com)
    // [impl->req~overleaf.overleaf-com~1]
    public static boolean isHostedByOverleaf(String server) {
        String host;
        try {
            host = toUri(server).getHost();
        } catch (IllegalArgumentException _) {
            return false;
        }
        if (host == null) {
            return false;
        }
        // A fully qualified name may end with a dot
        String lowerCaseHost = StringUtil.removeStringAtTheEnd(host.toLowerCase(Locale.ROOT), ".");
        return Stream.of("overleaf.com", "sharelatex.com")
                     .anyMatch(domain -> lowerCaseHost.equals(domain) || lowerCaseHost.endsWith("." + domain));
    }

    /// Logs in with email and password. Works for servers that do not ask for a captcha.
    ///
    /// @throws IOException with the server's reason if it refused the login
    public static OverleafClient login(String server, String email, String password) throws IOException {
        OverleafClient client = new OverleafClient(server);
        String csrfToken = Jsoup.parse(client.get("login").body())
                                .select("input[name=_csrf]")
                                .attr("value");
        String credentials = OverleafSocket.MAPPER.writeValueAsString(OverleafSocket.MAPPER.createObjectNode()
                                                                                           .put("_csrf", csrfToken)
                                                                                           .put("email", email)
                                                                                           .put("password", password));
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(client.server.resolve("login"))
                                                               .header("Content-Type", "application/json")
                                                               .header("Accept", "application/json")
                                                               .POST(HttpRequest.BodyPublishers.ofString(credentials)));
        if (response.statusCode() >= 400) {
            throw new IOException(describeRefusal(response));
        }
        return client;
    }

    /// Takes over the session of a browser, for servers whose login needs single sign-on.
    ///
    /// @param sessionCookie the session cookie as shown by the browser: `name=value`, or the value alone if the cookie is named `overleaf_session2`
    // [impl->req~overleaf.login~1]
    public static OverleafClient withSessionCookie(String server, String sessionCookie) {
        OverleafClient client = new OverleafClient(server);
        String[] nameAndValue = sessionCookie.strip().split("=", 2);
        HttpCookie cookie = nameAndValue.length == 2
                            ? new HttpCookie(nameAndValue[0], nameAndValue[1])
                            : new HttpCookie(DEFAULT_SESSION_COOKIE, nameAndValue[0]);
        cookie.setPath("/");
        cookie.setVersion(0);
        client.cookies.getCookieStore().add(client.server, cookie);
        return client;
    }

    private static String describeRefusal(HttpResponse<String> response) {
        try {
            JsonNode message = OverleafSocket.MAPPER.readTree(response.body()).path("message");
            String text = message.path("text").asString(message.path("key").asString(""));
            if (!text.isEmpty()) {
                return text;
            }
        } catch (JacksonException _) {
            // Not JSON: the status has to do
        }
        return "HTTP " + response.statusCode();
    }

    /// @throws IOException if the session is not (or no longer) logged in
    public List<OverleafProject> getProjects() throws IOException {
        HttpResponse<String> response = get("user/projects");
        if (response.statusCode() != 200) {
            throw new IOException(Localization.lang("Not logged in at %0", server.toString()));
        }
        List<OverleafProject> projects = new ArrayList<>();
        OverleafSocket.MAPPER.readTree(response.body())
                             .path("projects")
                             .forEach(project -> projects.add(new OverleafProject(project.path("_id").asString(), project.path("name").asString())));
        return projects;
    }

    /// Opens the real-time connection to a project.
    ///
    /// @param eventListener see [OverleafSocket]
    OverleafSocket open(OverleafProject project, BiConsumer<String, JsonNode> eventListener) throws IOException {
        String query = "?projectId=" + project.id();
        // Answer: `<session id>:<heartbeat timeout>:<close timeout>:<transports>`
        HttpResponse<String> handshake = get("socket.io/1/" + query + "&t=" + System.currentTimeMillis());
        if (handshake.statusCode() != 200) {
            throw new IOException(Localization.lang("Overleaf refused the connection: %0", handshake.body()));
        }
        String sessionId = handshake.body().split(":", 2)[0];
        // http becomes ws, https becomes wss
        URI address = URLUtil.createUri("ws" + server.toString().substring("http".length()) + "socket.io/1/websocket/" + sessionId + query);
        OverleafSocket socket = new OverleafSocket(eventListener);
        try {
            http.newWebSocketBuilder()
                .header("Origin", StringUtil.removeStringAtTheEnd(server.toString(), "/"))
                .connectTimeout(TIMEOUT)
                .buildAsync(address, socket)
                .join();
        } catch (CompletionException e) {
            throw new IOException(Localization.lang("Could not connect to Overleaf"), e);
        }
        return socket;
    }

    private HttpResponse<String> get(String path) throws IOException {
        return send(HttpRequest.newBuilder(server.resolve(path)).GET());
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException {
        try {
            return http.send(request.timeout(TIMEOUT).build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(Localization.lang("Interrupted while waiting for Overleaf"), e);
        }
    }
}
