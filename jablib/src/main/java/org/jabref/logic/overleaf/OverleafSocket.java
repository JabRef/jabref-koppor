package org.jabref.logic.overleaf;

import java.io.IOException;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import org.jabref.logic.l10n.Localization;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// The real-time connection to one Overleaf project. Overleaf still speaks version 0.9 of the socket.io protocol
/// (<https://github.com/socketio/socket.io-spec/tree/0.9.x>): text frames of the form `type:id:endpoint:data`.
///
/// The server joins the project named in the handshake by itself and answers with a `joinProjectResponse` event.
@NullMarked
public class OverleafSocket implements WebSocket.Listener, AutoCloseable {

    /// Name of the pseudo event reported to the listener when the connection is gone
    public static final String CLOSED = "closed";

    static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Logger LOGGER = LoggerFactory.getLogger(OverleafSocket.class);
    private static final int TIMEOUT_SECONDS = 30;

    /// A frame of the socket.io 0.9 protocol
    record Frame(char type, String id, String data) {
        static Frame parse(String text) {
            String[] parts = text.split(":", 4);
            return new Frame(text.charAt(0), parts.length > 1 ? parts[1] : "", parts.length > 3 ? parts[3] : "");
        }
    }

    private final Map<Integer, CompletableFuture<JsonNode>> acknowledgements = new ConcurrentHashMap<>();
    private final AtomicInteger messageId = new AtomicInteger();
    private final CompletableFuture<JsonNode> project = new CompletableFuture<>();
    private final StringBuilder partialText = new StringBuilder();
    private final BiConsumer<String, JsonNode> eventListener;
    private volatile @Nullable WebSocket webSocket;
    private volatile boolean closed;

    /// @param eventListener receives the name and the arguments of each event of the server, and [#CLOSED] once
    OverleafSocket(BiConsumer<String, JsonNode> eventListener) {
        this.eventListener = eventListener;
    }

    /// @return the project as described by the server, with its tree of folders and documents
    JsonNode awaitProject() throws IOException {
        return await(project);
    }

    /// Calls a remote procedure of the server and waits for its answer.
    ///
    /// @return the arguments of the answer, without the leading error argument
    public JsonNode call(String name, Object... arguments) throws IOException {
        int id = messageId.incrementAndGet();
        CompletableFuture<JsonNode> acknowledgement = new CompletableFuture<>();
        acknowledgements.put(id, acknowledgement);
        ObjectNode event = MAPPER.createObjectNode();
        event.put("name", name);
        event.set("args", MAPPER.valueToTree(arguments));
        try {
            send("5:" + id + "+::" + MAPPER.writeValueAsString(event));
            return await(acknowledgement);
        } finally {
            acknowledgements.remove(id);
        }
    }

    private static JsonNode await(CompletableFuture<JsonNode> future) throws IOException {
        try {
            return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(Localization.lang("Interrupted while waiting for Overleaf"), e);
        } catch (ExecutionException e) {
            throw new IOException(String.valueOf(e.getCause() == null ? e.getMessage() : e.getCause().getMessage()), e);
        } catch (TimeoutException e) {
            throw new IOException(Localization.lang("Overleaf did not answer in time"), e);
        }
    }

    /// One message at a time: [WebSocket#sendText] must not be called again before the previous send has completed.
    private synchronized void send(String frame) throws IOException {
        WebSocket socket = webSocket;
        if (socket == null || closed) {
            throw new IOException(Localization.lang("Not connected to Overleaf"));
        }
        LOGGER.trace("Sending {}", frame);
        try {
            socket.sendText(frame, true).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(Localization.lang("Interrupted while waiting for Overleaf"), e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException(Localization.lang("Connection to Overleaf lost"), e);
        }
    }

    @Override
    public void onOpen(WebSocket webSocket) {
        this.webSocket = webSocket;
        webSocket.request(1);
    }

    @Override
    public @Nullable CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        partialText.append(data);
        if (last) {
            String text = partialText.toString();
            partialText.setLength(0);
            try {
                handle(Frame.parse(text));
            } catch (IOException | JacksonException e) {
                LOGGER.warn("Could not handle message of Overleaf: {}", text, e);
            }
        }
        webSocket.request(1);
        return null;
    }

    private void handle(Frame frame) throws IOException {
        LOGGER.trace("Received {}", frame);
        switch (frame.type()) {
            case '0' ->
                    connectionLost(Localization.lang("Connection to Overleaf lost"));
            case '2' ->
                    send("2::");
            case '5' -> {
                JsonNode event = MAPPER.readTree(frame.data());
                String name = event.path("name").asString("");
                JsonNode arguments = event.path("args");
                switch (name) {
                    case "joinProjectResponse" ->
                            project.complete(arguments.path(0).path("project"));
                    case "connectionRejected" ->
                            connectionLost(Localization.lang("Overleaf refused the connection: %0", arguments.path(0).path("message").asString("")));
                    default ->
                            eventListener.accept(name, arguments);
                }
            }
            case '6' -> {
                // data is `id` or `id+[arguments]`
                String[] parts = frame.data().split("\\+", 2);
                CompletableFuture<JsonNode> acknowledgement = acknowledgements.get(Integer.parseInt(parts[0]));
                if (acknowledgement == null) {
                    return;
                }
                ArrayNode arguments = parts.length > 1 ? (ArrayNode) MAPPER.readTree(parts[1]) : MAPPER.createArrayNode();
                JsonNode error = arguments.path(0);
                if (error.isMissingNode() || error.isNull()) {
                    if (!arguments.isEmpty()) {
                        arguments.remove(0);
                    }
                    acknowledgement.complete(arguments);
                } else {
                    acknowledgement.completeExceptionally(new IOException(error.path("message").asString(error.toString())));
                }
            }
            case '7' ->
                    connectionLost(Localization.lang("Overleaf refused the connection: %0", frame.data()));
            default -> {
                // 1 (connected), 8 (no operation)
            }
        }
    }

    @Override
    public @Nullable CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        connectionLost(Localization.lang("Connection to Overleaf lost"));
        return null;
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        LOGGER.debug("Connection to Overleaf failed", error);
        connectionLost(Localization.lang("Connection to Overleaf lost"));
    }

    private void connectionLost(String message) {
        boolean report;
        synchronized (this) {
            report = !closed;
            closed = true;
        }
        IOException exception = new IOException(message);
        project.completeExceptionally(exception);
        new ArrayList<>(acknowledgements.values()).forEach(acknowledgement -> acknowledgement.completeExceptionally(exception));
        WebSocket socket = webSocket;
        if (socket != null) {
            socket.abort();
        }
        if (report) {
            eventListener.accept(CLOSED, MAPPER.createArrayNode().add(message));
        }
    }

    boolean isClosed() {
        return closed;
    }

    /// Closes the connection without reporting [#CLOSED].
    @Override
    public void close() {
        synchronized (this) {
            closed = true;
        }
        WebSocket socket = webSocket;
        if (socket != null) {
            socket.abort();
        }
    }

    /// Overleaf sends the lines of a document as UTF-8 bytes held in a string of Latin-1 characters.
    static String decode(String line) {
        return new String(line.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }

    static List<String> decode(JsonNode lines) {
        List<String> result = new ArrayList<>();
        lines.forEach(line -> result.add(decode(line.asString())));
        return result;
    }
}
