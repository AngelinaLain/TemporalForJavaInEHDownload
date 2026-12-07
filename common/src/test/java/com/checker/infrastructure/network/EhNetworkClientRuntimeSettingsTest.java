package com.checker.infrastructure.network;

import com.checker.config.EhNetworkConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EhNetworkClientRuntimeSettingsTest {
    @Test
    void appliesAndClearsSavedCookiePoolWithoutRestart() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String cookie = exchange.getRequestHeaders().getFirst("Cookie");
            byte[] body = (cookie == null ? "none" : cookie).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        try {
            EhNetworkConfig config = new EhNetworkConfig();
            config.getRateLimit().setEnabled(false);
            EhNetworkClient client = new EhNetworkClient();
            ReflectionTestUtils.setField(client, "netConfig", config);
            client.init();
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            assertEquals("none", client.getHtml(url));
            EhNetworkConfig.Cookies account = new EhNetworkConfig.Cookies();
            account.setMemberId("123");
            account.setPassHash("abc");
            client.applyCookieAccounts(List.of(account));
            assertEquals("ipb_member_id=123; ipb_pass_hash=abc;", client.getHtml(url));
            client.applyCookieAccounts(List.of());
            assertEquals("none", client.getHtml(url));
        } finally { server.stop(0); }
    }

    @Test
    void usesNewProxyForRequestsAfterRuntimeUpdate() throws Exception {
        HttpServer proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy.createContext("/", exchange -> {
            byte[] body = "via-proxy".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        proxy.start();
        try {
            EhNetworkConfig config = new EhNetworkConfig();
            config.getRateLimit().setEnabled(false);
            EhNetworkClient client = new EhNetworkClient();
            ReflectionTestUtils.setField(client, "netConfig", config);
            client.init();
            EhNetworkConfig.Proxy setting = new EhNetworkConfig.Proxy();
            setting.setType("http");
            setting.setHost("127.0.0.1");
            setting.setPort(proxy.getAddress().getPort());
            client.applyRuntimeSettings(List.of(setting), config.getRateLimit());

            assertEquals("via-proxy", client.getHtml("http://example.invalid/gallery"));
        } finally {
            proxy.stop(0);
        }
    }
}
