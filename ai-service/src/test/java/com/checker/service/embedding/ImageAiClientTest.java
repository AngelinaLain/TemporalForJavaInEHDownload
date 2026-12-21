package com.checker.service.embedding;

import com.checker.config.ImageAiProperties;
import com.checker.config.VisualEmbeddingProperties;
import com.checker.dedupe.VisualThumbnail;
import com.checker.web.embedding.VisualEmbeddingController;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ImageAiClientTest {
    private final ImageAiProperties config = new ImageAiProperties();

    @Test
    void disabledAndUnreachableServerPreserveLocalStatus() {
        assertEquals(Map.of("remoteEnabled", false), new ImageAiClient(config).status());
        config.setEnabled(true);
        assertNotNull(new ImageAiClient(config).status().get("remoteError"));
    }

    @Test
    void authenticatedBatchRetriesBusyDeviceAndRejectsChangedVersions() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        var json = new ObjectMapper();
        float[] vector = new float[384];
        vector[0] = 1;
        server.createContext("/v1/embedding/batch", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.ISO_8859_1);
            if (!"test-only".equals(exchange.getRequestHeaders().getFirst("X-API-Key"))
                    || !body.contains("name=\"images\"") || !exchange.getRequestURI().getQuery().equals("model=dinov2")) {
                exchange.sendResponseHeaders(400, -1);
            } else if (requests.incrementAndGet() == 1) {
                exchange.getResponseHeaders().set("Retry-After", "0");
                exchange.sendResponseHeaders(429, -1);
            } else {
                byte[] result = json.writeValueAsBytes(Map.of("model", "dino", "model_version", "v1",
                        "dimension", 384, "count", 1, "embeddings", List.of(vector), "inference_ms", 123));
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, result.length);
                exchange.getResponseBody().write(result);
            }
            exchange.close();
        });
        server.start();
        try {
            config.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            config.setEnabled(true);
            config.setApiKey("test-only");
            var client = new ImageAiClient(config);
            var mvc = MockMvcBuilders.standaloneSetup(
                    new VisualEmbeddingController(new VisualEmbeddingService(new VisualEmbeddingProperties()), client)).build();
            var page = new MockMultipartFile("images", "page.png", "image/png", new byte[]{1});
            mvc.perform(multipart("/api/ai/embedding/batch").file(page).param("model", "dinov2").param("version", "v1"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.vectors[0][0]").value(1));
            assertEquals(2, requests.get());
            assertThrows(IllegalStateException.class, () -> client.images("dinov2", "old", List.of(page)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "IMAGE_AI_SMOKE", matches = "true")
    void realGpuAcceptsSyntheticThumbnailsAndMatchesClipTextSpace() throws Exception {
        config.setEnabled(true);
        config.setBaseUrl(System.getenv("IMAGE_AI_BASE_URL"));
        config.setApiKey(System.getenv("IMAGE_AI_API_KEY"));
        var client = new ImageAiClient(config);
        var status = client.status();
        assertNotNull(status.get("dinoVersion"));
        assertNotNull(status.get("clipVersion"));
        var image = new BufferedImage(700, 1000, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.drawRect(100, 100, 400, 400);
        graphics.drawString("TEST", 240, 250);
        graphics.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        for (String name : List.of("dinov2", "clip")) {
            boolean clip = name.equals("clip");
            String version = (String) status.get(clip ? "clipVersion" : "dinoVersion");
            var file = new MockMultipartFile("images", VisualThumbnail.png(VisualThumbnail.decode(out.toByteArray(), 40_000_000), clip));
            var batch = client.images(name, version, List.of(file, file));
            assertEquals(2, batch.vectors().length);
            assertArrayEquals(batch.vectors()[0], batch.vectors()[1], 0.0001f);
            if (clip) assertEquals(version, client.texts(version, List.of("a blank page", "a comic page")).version());
        }
    }
}
