package com.checker.manager.komga;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class PixivCollectionChangesTest {
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, List<String>> remote = new ConcurrentHashMap<>();
    private final List<String> writes = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private PixivKomgaManager komga;
    private volatile boolean failOld;
    private volatile boolean createConflict;

    @BeforeEach void start() throws IOException {
        remote.put("target", List.of("existing"));
        remote.put("old", List.of("a", "keep"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/collections", this::handle);
        server.start();
        komga = new PixivKomgaManager("http://127.0.0.1:" + server.getAddress().getPort(), "demo", json);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String id = path.substring(path.lastIndexOf('/') + 1);
        String method = exchange.getRequestMethod();
        int status = 200;
        Object response = Map.of();
        if ("GET".equals(method)) {
            if (id.equals("collections")) {
                response = Map.of("content", remote.containsKey("target")
                        ? List.of(Map.of("name", "[Pixiv] Target", "id", "target")) : List.of());
            } else response = Map.of("seriesIds", remote.get(id));
        } else {
            writes.add(method + " " + id);
            if ("POST".equals(method) && createConflict) {
                remote.put("target", List.of("concurrent"));
                status = 409;
            } else if ("DELETE".equals(method)) remote.remove(id);
            else if (id.equals("old") && failOld) status = 500;
            else {
                if ("POST".equals(method)) {
                    id = "target";
                    response = Map.of("id", id);
                }
                var body = json.readTree(exchange.getRequestBody());
                remote.put(id, List.of(json.treeToValue(body.get("seriesIds"), String[].class)));
            }
        }
        byte[] bytes = json.writeValueAsBytes(response);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) { out.write(bytes); }
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void failedOldCollectionPatchRestoresTargetWithoutRemovingExistingSeries() {
        failOld = true;
        assertThrows(IOException.class, () -> komga.applyCollectionChanges("Target", Set.of("a", "b"),
                Map.of("old", Set.of("a")), id -> fail("must not commit")));
        assertEquals(List.of("existing"), remote.get("target"));
        assertEquals(List.of("a", "keep"), remote.get("old"));
        assertEquals(List.of("PATCH target", "PATCH old", "PATCH target"), writes);
    }

    @Test void localCommitFailureRestoresBothCollectionsInReverseOrder() {
        assertThrows(IllegalStateException.class, () -> komga.applyCollectionChanges("Target", Set.of("a"),
                Map.of("old", Set.of("a")), id -> { throw new IllegalStateException("db offline"); }));
        assertEquals(List.of("existing"), remote.get("target"));
        assertEquals(List.of("a", "keep"), remote.get("old"));
        assertEquals(List.of("PATCH target", "PATCH old", "PATCH old", "PATCH target"), writes);
    }

    @Test void failedCommitDeletesOnlyNewlyCreatedCollection() {
        remote.remove("target");
        assertThrows(IllegalStateException.class, () -> komga.applyCollectionChanges("Target", Set.of("a"),
                Map.of(), id -> { throw new IllegalStateException("db offline"); }));
        assertFalse(remote.containsKey("target"));
        assertEquals(List.of("POST collections", "DELETE target"), writes);
    }

    @Test void creationConflictDoesNotDeleteAnotherWritersCollectionOnFailure() {
        remote.remove("target");
        createConflict = true;
        assertThrows(IllegalStateException.class, () -> komga.applyCollectionChanges("Target", Set.of("a"),
                Map.of(), id -> { throw new IllegalStateException("db offline"); }));
        assertEquals(List.of("concurrent"), remote.get("target"));
        assertEquals(List.of("POST collections", "PATCH target", "PATCH target"), writes);
    }

    @Test void concurrentRemoteChangeIsPreservedAndReported() {
        IOException error = assertThrows(IOException.class, () -> komga.applyCollectionChanges("Target",
                Set.of("a"), Map.of(), id -> {
                    remote.put(id, List.of("existing", "a", "external"));
                    throw new IllegalStateException("db offline");
                }));
        assertTrue(error.getMessage().contains("target"));
        assertEquals(List.of("existing", "a", "external"), remote.get("target"));
    }

    @Test void batchPatchesOncePerCollectionAndRetryIsIdempotent() throws Exception {
        for (int i = 0; i < 2; i++)
            komga.applyCollectionChanges("Target", Set.of("a", "b"), Map.of("old", Set.of("a")),
                    id -> assertEquals("target", id));
        assertEquals(Set.of("existing", "a", "b"), Set.copyOf(remote.get("target")));
        assertEquals(List.of("keep"), remote.get("old"));
        assertEquals(List.of("PATCH target", "PATCH old"), writes);
    }
}
