package com.checker.web.update;

import com.checker.web.update.SystemUpdateController.Request;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.*;

class SystemUpdateControllerTest {
    @TempDir Path dir;
    private final ObjectMapper json = new ObjectMapper();
    private final Request request = new Request("a".repeat(40));

    @Test void onlineAgentAcceptsOnlyOnePinnedRequest() throws Exception {
        var api = new SystemUpdateController(dir.toString(), "running", json);
        assertEquals(503, api.install(request).getCode());
        var agent = new SystemUpdateController.Agent("running", "", "idle", "ready", 1);
        json.writeValue(dir.resolve("state.json").toFile(), agent);
        var heartbeat = Files.writeString(dir.resolve("heartbeat"), "");
        assertEquals(400, api.install(new Request("main; ls")).getCode());
        assertEquals(400, api.install(new Request("abcdef")).getCode());
        assertTrue(api.install(request).getData().pending());
        assertEquals(409, api.install(new Request("b".repeat(40))).getCode());
        assertEquals(request, json.readValue(dir.resolve("request.json").toFile(), Request.class));
        Files.setLastModifiedTime(heartbeat, FileTime.fromMillis(1));
        assertFalse(api.status().getData().online());
        assertEquals("running", api.status().getData().revision());
    }

    @Configuration @EnableMethodSecurity static class Secure {}

    @Test void onlyAdministratorsCanReadOrInstall() throws Exception {
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(Secure.class);
            ctx.registerBean(SystemUpdateController.class, () -> new SystemUpdateController("", "", json));
            ctx.refresh();
            var api = ctx.getBean(SystemUpdateController.class);
            var context = SecurityContextHolder.getContext();
            context.setAuthentication(new TestingAuthenticationToken("reader", "", "ROLE_USER"));
            assertThrows(AccessDeniedException.class, api::status);
            assertThrows(AccessDeniedException.class, () -> api.install(request));
            context.setAuthentication(new TestingAuthenticationToken("admin", "", "ROLE_ADMIN"));
            assertFalse(api.status().getData().online());
            assertEquals(503, api.install(request).getCode());
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
