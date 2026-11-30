package com.checker.manager.komga;

import com.checker.archive.ArchiveTargetConfig;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/** Every operation is scoped to the configured Pixiv library ID. */
@Component
public class PixivKomgaManager {
    private final OkHttpClient http = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(30)).build();
    private final ObjectMapper mapper;
    private final String base;
    private final String apiKey;

    public PixivKomgaManager(@Value("${pixiv.komga.url:}") String url,
                             @Value("${pixiv.komga.api-key:}") String apiKey, ObjectMapper mapper) {
        this.base = url == null ? "" : url.replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.mapper = mapper;
    }

    public String scanAndConfirm(ArchiveTargetConfig target, String relativeDir, String filename,
                                 String prefix, String title, PixivCrawlActivity.Novel novel) throws Exception {
        if (base.isBlank() || apiKey == null || apiKey.isBlank()) throw new IllegalStateException("Komga is not configured");
        Request scan = authorized(base + "/api/v1/libraries/" + target.komgaLibraryId() + "/scan")
                .post(RequestBody.create(new byte[0])).build();
        execute(scan);
        for (int attempt = 0; attempt < 40; attempt++) {
            String bookId = findExact(target, relativeDir, filename, prefix, title);
            if (bookId != null) {
                updateMetadata(bookId, title, novel);
                return bookId;
            }
            Thread.sleep(15_000);
        }
        throw new IOException("Komga did not index the Pixiv EPUB within 10 minutes");
    }

    private String findExact(ArchiveTargetConfig target, String relativeDir, String filename,
                             String prefix, String title) throws IOException {
        if (!target.accepts(filename, prefix)) throw new IllegalArgumentException("Unexpected archive filename prefix");
        String libraryId = target.komgaLibraryId();
        String found = null;
        for (String term : List.of(prefix, title)) {
            for (int index = 0; index < 10; index++) {
                HttpUrl url = HttpUrl.get(base + "/api/v1/books/list").newBuilder()
                        .addQueryParameter("size", "50").addQueryParameter("page", String.valueOf(index)).build();
                byte[] json = mapper.writeValueAsBytes(Map.of("fullTextSearch", term,
                        "condition", Map.of("libraryId", Map.of("operator", "is", "value", libraryId))));
                Request request = authorized(url.toString()).post(RequestBody.create(json, MediaType.get("application/json"))).build();
                JsonNode page = mapper.readTree(execute(request));
                JsonNode content = page.path("content");
                if (!content.isArray()) throw new IOException("Invalid Komga search result");
                for (JsonNode book : content) {
                    if (!libraryId.equals(book.path("libraryId").asText()) || book.path("deleted").asBoolean()) continue;
                    String physical = physicalPath(book.path("url").asText(""));
                    String expected = "/" + relativeDir.replace('\\', '/') + "/" + filename;
                    if (physical == null || !physical.endsWith(expected)) continue;
                    if (found != null && !found.equals(book.path("id").asText())) throw new IOException("Ambiguous Komga book match");
                    found = book.path("id").asText();
                }
                if (page.path("last").asBoolean(true)) break;
                if (index == 9) throw new IOException("Komga search result exceeds safe pagination limit");
            }
        }
        return found;
    }

    private static String physicalPath(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            String path = raw.startsWith("file:") ? URI.create(raw.replace(" ", "%20")).getPath() : raw;
            return path == null ? null : path.replace('\\', '/');
        } catch (IllegalArgumentException e) { return null; }
    }

    private void updateMetadata(String id, String title, PixivCrawlActivity.Novel novel) throws IOException {
        List<String> tags = novel.tags() == null ? List.of() : novel.tags();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("title", title);
        metadata.put("titleLock", true);
        metadata.put("tags", tags);
        metadata.put("tagsLock", true);
        if (novel.authorName() != null && !novel.authorName().isBlank()) {
            metadata.put("authors", List.of(Map.of("name", novel.authorName(), "role", "writer")));
            metadata.put("authorsLock", true);
        }
        if (novel.caption() != null && !novel.caption().isBlank()) {
            metadata.put("summary", novel.caption());
            metadata.put("summaryLock", true);
        }
        byte[] json = mapper.writeValueAsBytes(metadata);
        Request request = authorized(base + "/api/v1/books/" + id + "/metadata")
                .patch(RequestBody.create(json, MediaType.get("application/json"))).build();
        execute(request);
    }

    private Request.Builder authorized(String url) {
        return new Request.Builder().url(url).header("X-API-Key", apiKey);
    }

    private byte[] execute(Request request) throws IOException {
        try (Response response = http.newCall(request).execute()) {
            if (!response.isSuccessful()) throw new IOException("Komga HTTP " + response.code());
            return response.body() == null ? new byte[0] : response.body().bytes();
        }
    }
}
