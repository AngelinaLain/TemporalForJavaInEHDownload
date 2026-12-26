package com.checker.manager.komga;

import com.checker.archive.ArchiveTargetConfig;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class PixivKomgaManagerTest {
    @Test
    void readProgressIsScopedToTheConfiguredLibrary() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/books/abc", exchange -> reply(exchange, 200, """
                {"id":"abc","libraryId":"lib","media":{"pagesCount":40},"readProgress":{"page":7,"completed":false}}
                """));
        server.start();
        try {
            var client = new PixivKomgaManager("http://127.0.0.1:" + server.getAddress().getPort(),
                    "test-key", new ObjectMapper());
            assertEquals(new PixivKomgaManager.ReadProgress(7, 40, false), client.readProgress("abc", "lib"));
            assertThrows(java.io.IOException.class, () -> client.readProgress("abc", "other"));
        } finally { server.stop(0); }
    }

    @Test
    void findsIndexedBookByPathWhenKomgaTextSearchMissesIt() throws Exception {
        AtomicInteger unfiltered = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/libraries/lib/scan", exchange -> reply(exchange, 200, "{}"));
        server.createContext("/api/v1/books/list", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (body.contains("fullTextSearch")) reply(exchange, 200, "{\"content\":[],\"last\":true}");
            else {
                unfiltered.incrementAndGet();
                reply(exchange, 200, "{\"content\":[{\"id\":\"book1\",\"libraryId\":\"lib\",\"url\":\"/pixiv_fiction/Collections/Series/Author/[pixiv-42] Novel.epub\"}],\"last\":true}");
            }
        });
        server.createContext("/api/v1/books/book1/metadata", exchange -> reply(exchange, 200, "{}"));
        server.start();
        try {
            var manager = new PixivKomgaManager("http://127.0.0.1:" + server.getAddress().getPort(),
                    "test-key", new ObjectMapper());
            var target = new ArchiveTargetConfig("/data/archive-pixiv", "", "lib", "[pixiv-");
            var novel = new PixivCrawlActivity.Novel(42, "Novel", "1", "Author", List.of(), "", null, null,
                    "Body", null);
            var result = manager.scanAndConfirm(target, "Collections/Series/Author", "[pixiv-42] Novel.epub",
                    "[pixiv-42]", "Novel", novel, null);
            assertEquals("book1", result.bookId());
            assertEquals(1, unfiltered.get());
        } finally { server.stop(0); }
    }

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

    @Test
    void removesOnlyRequestedSeriesFromKomgaCollection() throws Exception {
        AtomicReference<String> patched = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/collections/old", exchange -> {
            if ("PATCH".equals(exchange.getRequestMethod())) {
                patched.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                reply(exchange, 200, "{}");
            } else reply(exchange, 200, "{\"seriesIds\":[\"keep\",\"remove\"]}");
        });
        server.start();
        try {
            var manager = new PixivKomgaManager("http://127.0.0.1:" + server.getAddress().getPort(),
                    "test-key", new ObjectMapper());
            manager.removeCollectionSeries("old", Set.of("remove"));
            assertEquals("{\"seriesIds\":[\"keep\"]}", patched.get());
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
