package com.checker.infrastructure.network;

import com.checker.shared.ErrorType;
import com.checker.config.EhNetworkConfig;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.temporal.failure.ApplicationFailure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EhNetworkClientDownloadTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private EhNetworkClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();

        EhNetworkConfig config = new EhNetworkConfig();
        config.getRateLimit().setEnabled(false);
        client = new EhNetworkClient();
        ReflectionTestUtils.setField(client, "netConfig", config);
        client.init();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    private void configureAccounts() {
        var config = (EhNetworkConfig) ReflectionTestUtils.getField(client, "netConfig");
        config.getDownload().setMaxAttempts(1);
        client.applyCookieAccounts(List.of("first", "second").stream().map(id -> {
            var account = new EhNetworkConfig.Cookies();
            account.setMemberId(id);
            account.setPassHash("demo");
            return account;
        }).toList());
    }

    @Test
    void switchesExpiredAccountWithoutLosingRangeOrSpendingIoRetry() throws Exception {
        configureAccounts();
        var calls = new java.util.concurrent.CopyOnWriteArrayList<String>();
        server.createContext("/switch", exchange -> {
            boolean first = exchange.getRequestHeaders().getFirst("Cookie").contains("id=first;");
            calls.add((first ? "first:" : "second:") + exchange.getRequestHeaders().getFirst("Range"));
            if (first) {
                exchange.getResponseHeaders().set("Content-Type", "text/html");
                send(exchange, 200, "Please login to continue".getBytes(StandardCharsets.UTF_8));
            } else {
                exchange.getResponseHeaders().set("Content-Range", "bytes 3-5/6");
                send(exchange, 206, "def".getBytes(StandardCharsets.UTF_8));
            }
        });
        Files.writeString(tempDir.resolve("a.zip.part"), "abc");
        Path target = tempDir.resolve("a.zip");
        assertEquals(6, client.downloadWithResume(url("/switch"), target));
        assertEquals("abcdef", Files.readString(target));
        assertEquals(List.of("first:bytes=3-", "second:bytes=3-"), calls);
    }

    @Test
    void stopsAfterEveryAccountExpired() {
        configureAccounts();
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/login", exchange -> {
            requests.incrementAndGet();
            exchange.getResponseHeaders().set("Content-Type", "text/html");
            send(exchange, 200, "ipb_login_form".getBytes(StandardCharsets.UTF_8));
        });
        var failure = assertThrows(ApplicationFailure.class,
                () -> client.downloadWithResume(url("/login"), tempDir.resolve("a.zip")));
        assertEquals(ErrorType.COOKIE_EXPIRED.getCode(), failure.getType());
        assertTrue(failure.isNonRetryable());
        assertEquals(2, requests.get());
    }

    @Test
    void resumesFromExistingPartWithValidatedContentRange() throws Exception {
        byte[] content = "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);
        AtomicReference<String> requestedRange = new AtomicReference<>();
        server.createContext("/resume", exchange -> {
            requestedRange.set(exchange.getRequestHeaders().getFirst("Range"));
            int start = Integer.parseInt(requestedRange.get().substring("bytes=".length(), requestedRange.get().length() - 1));
            byte[] remainder = java.util.Arrays.copyOfRange(content, start, content.length);
            exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
            exchange.getResponseHeaders().add("Content-Range", "bytes " + start + "-" + (content.length - 1) + "/" + content.length);
            exchange.getResponseHeaders().add("ETag", "\"archive-v1\"");
            send(exchange, 206, remainder);
        });

        Path target = tempDir.resolve("resume.zip");
        Files.write(target.resolveSibling("resume.zip.part"), java.util.Arrays.copyOf(content, 9));

        long bytes = client.downloadWithResume(url("/resume"), target);

        assertEquals("bytes=9-", requestedRange.get());
        assertEquals(content.length, bytes);
        assertArrayEquals(content, Files.readAllBytes(target));
    }

    @Test
    void truncatesOldPartWhenServerIgnoresRange() throws Exception {
        byte[] content = "complete replacement archive".getBytes(StandardCharsets.UTF_8);
        server.createContext("/full", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
            send(exchange, 200, content);
        });
        Path target = tempDir.resolve("full.zip");
        Files.writeString(target.resolveSibling("full.zip.part"), "stale-prefix");

        client.downloadWithResume(url("/full"), target);

        assertArrayEquals(content, Files.readAllBytes(target));
    }

    @Test
    void resetsPartWhen416TotalDoesNotMatchLocalSize() throws Exception {
        byte[] content = "fresh archive content".getBytes(StandardCharsets.UTF_8);
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/range-reset", exchange -> {
            if (calls.getAndIncrement() == 0) {
                exchange.getResponseHeaders().add("Content-Range", "bytes */" + content.length);
                exchange.sendResponseHeaders(416, -1);
                exchange.close();
                return;
            }
            exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
            exchange.getResponseHeaders().add("Content-Range", "bytes 0-" + (content.length - 1) + "/" + content.length);
            send(exchange, 206, content);
        });
        Path target = tempDir.resolve("reset.zip");
        Files.writeString(target.resolveSibling("reset.zip.part"), "cache-that-is-too-long-for-the-new-file");

        client.downloadWithResume(url("/range-reset"), target);

        assertEquals(2, calls.get());
        assertArrayEquals(content, Files.readAllBytes(target));
    }

    @Test
    void retriesSocketReadTimeoutInsteadOfTreatingItAsCancellation() throws Exception {
        byte[] content = "download after transient timeout".getBytes(StandardCharsets.UTF_8);
        AtomicInteger calls = new AtomicInteger();
        EhNetworkConfig config = (EhNetworkConfig) ReflectionTestUtils.getField(client, "netConfig");
        config.getDownload().setReadTimeoutSeconds(1);
        config.getDownload().setMaxAttempts(2);
        config.getDownload().setInitialBackoffSeconds(1);
        config.getDownload().setMaxBackoffSeconds(1);

        server.createContext("/timeout-retry", exchange -> {
            if (calls.getAndIncrement() == 0) {
                try {
                    Thread.sleep(1_500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            exchange.getResponseHeaders().add("Content-Type", "application/octet-stream");
            send(exchange, 200, content);
        });

        Path target = tempDir.resolve("timeout-retry.zip");
        long bytes = client.downloadWithResume(url("/timeout-retry"), target);

        assertEquals(2, calls.get());
        assertEquals(content.length, bytes);
        assertArrayEquals(content, Files.readAllBytes(target));
    }

    @Test
    void expiredHtmlDownloadUrlReturnsImmediatelyForWorkflowRefresh() {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/expired", exchange -> {
            calls.incrementAndGet();
            exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
            send(exchange, 200, "temporary archive link expired".getBytes(StandardCharsets.UTF_8));
        });

        Path target = tempDir.resolve("expired.zip");
        ApplicationFailure failure = assertThrows(ApplicationFailure.class,
                () -> client.downloadWithResume(url("/expired"), target));

        assertEquals(ErrorType.DOWNLOAD_URL_EXPIRED.getCode(), failure.getType());
        assertEquals(1, calls.get(), "同一个失效直链不应进行 8 次网络重试");
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static void send(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.sendResponseHeaders(status, body.length);
        try (var out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
