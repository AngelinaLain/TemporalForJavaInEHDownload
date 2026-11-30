package com.checker.manager.komga;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PixivKomgaManagerTest {
    @Test
    void reusesExistingCollectionEvenWhenKomgaNameSearchWouldMissIt() throws Exception {
        AtomicInteger creates = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/books/book1", exchange -> reply(exchange, 200,
                "{\"libraryId\":\"lib\",\"seriesId\":\"series1\"}"));
        server.createContext("/api/v1/collections/collection1", exchange -> reply(exchange, 200,
                "{\"seriesIds\":[\"series1\"]}"));
        server.createContext("/api/v1/collections", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                creates.incrementAndGet(); reply(exchange, 400, "Collection name already exists");
            } else if (exchange.getRequestURI().getRawQuery().contains("search=")) {
                reply(exchange, 200, "{\"content\":[],\"last\":true}");
            } else {
                reply(exchange, 200, "{\"content\":[{\"id\":\"collection1\",\"name\":\"[Pixiv] Series\"}],\"last\":true}");
            }
        });
        server.start();
        try {
            var manager = new PixivKomgaManager("http://127.0.0.1:" + server.getAddress().getPort(),
                    "test-key", new ObjectMapper());
            assertEquals("collection1", manager.ensureCollectionMembership("Series", "book1", "lib"));
            assertEquals(0, creates.get());
        } finally { server.stop(0); }
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
            throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) { output.write(bytes); }
    }
}
