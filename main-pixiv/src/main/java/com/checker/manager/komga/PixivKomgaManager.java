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
import java.util.ArrayList;
import java.util.LinkedHashSet;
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

    public ScanResult scanAndConfirm(ArchiveTargetConfig target, String relativeDir, String filename,
                                     String prefix, String title, PixivCrawlActivity.Novel novel,
                                     String collectionName) throws Exception {
        if (base.isBlank() || apiKey == null || apiKey.isBlank()) throw new IllegalStateException("Komga is not configured");
        Request scan = authorized(base + "/api/v1/libraries/" + target.komgaLibraryId() + "/scan")
                .post(RequestBody.create(new byte[0])).build();
        execute(scan);
        for (int attempt = 0; attempt < 40; attempt++) {
            String bookId = findExact(target, relativeDir, filename, prefix, title);
            if (bookId != null) {
                updateMetadata(bookId, title, novel);
                String collectionId = collectionName == null ? null :
                        ensureCollectionMembership(collectionName, bookId, target.komgaLibraryId());
                return new ScanResult(bookId, collectionId);
            }
            Thread.sleep(15_000);
        }
        throw new IOException("Komga did not index the Pixiv EPUB within 10 minutes");
    }

    /** Indexes a complete series with one library scan instead of a scan for each chapter. */
    public List<ScanResult> scanAndConfirmBatch(ArchiveTargetConfig target, List<BatchBook> books,
                                                String collectionName) throws Exception {
        if (books == null || books.isEmpty()) throw new IllegalArgumentException("No Pixiv books to index");
        if (base.isBlank() || apiKey == null || apiKey.isBlank()) throw new IllegalStateException("Komga is not configured");
        for (BatchBook book : books)
            if (!target.accepts(book.filename(), book.prefix()))
                throw new IllegalArgumentException("Unexpected archive filename prefix");
        Request scan = authorized(base + "/api/v1/libraries/" + target.komgaLibraryId() + "/scan")
                .post(RequestBody.create(new byte[0])).build();
        execute(scan);
        ScanResult[] results = new ScanResult[books.size()];
        for (int attempt = 0; attempt < 40; attempt++) {
            boolean complete = true;
            for (int index = 0; index < books.size(); index++) {
                if (results[index] != null) continue;
                BatchBook book = books.get(index);
                String id = findExact(target, book.relativeDir(), book.filename(), book.prefix(), book.title());
                if (id == null) { complete = false; continue; }
                updateMetadata(id, book.title(), book.metadata());
                results[index] = new ScanResult(id, null);
            }
            if (complete) {
                String collectionId = collectionName == null ? null :
                        ensureCollectionMembership(collectionName, results[0].bookId(), target.komgaLibraryId());
                List<ScanResult> confirmed = new ArrayList<>(results.length);
                for (ScanResult result : results) confirmed.add(new ScanResult(result.bookId(), collectionId));
                return confirmed;
            }
            Thread.sleep(15_000);
        }
        throw new IOException("Komga did not index every Pixiv chapter within 10 minutes");
    }

    public void scanAndConfirmRemoved(ArchiveTargetConfig target, String relativeDir,
                                      String filename, String prefix) throws Exception {
        Request scan = authorized(base + "/api/v1/libraries/" + target.komgaLibraryId() + "/scan")
                .post(RequestBody.create(new byte[0])).build();
        execute(scan);
        String title = filename.substring(prefix.length(), filename.length() - ".epub".length()).trim();
        for (int attempt = 0; attempt < 40; attempt++) {
            if (findExact(target, relativeDir, filename, prefix, title) == null) return;
            Thread.sleep(15_000);
        }
        throw new IOException("Komga still lists the removed combined EPUB after 10 minutes");
    }

    /** Komga collections contain Series IDs. Confirm the book belongs to the Pixiv library first. */
    public synchronized String ensureCollectionMembership(String name, String bookId, String libraryId) throws IOException {
        JsonNode book = mapper.readTree(execute(authorized(base + "/api/v1/books/" + bookId).get().build()));
        if (!libraryId.equals(book.path("libraryId").asText()))
            throw new IOException("Komga book belongs to another library");
        String seriesId = book.path("seriesId").asText("");
        if (seriesId.isBlank()) throw new IOException("Komga book has no Series ID");
        String komgaName = "[Pixiv] " + name;
        String id = findCollectionId(komgaName);
        if (id.isBlank()) {
            byte[] body = mapper.writeValueAsBytes(Map.of("name", komgaName, "ordered", false,
                    "seriesIds", List.of(seriesId)));
            try {
                byte[] createdBody = execute(authorized(base + "/api/v1/collections")
                        .post(RequestBody.create(body, MediaType.get("application/json"))).build());
                JsonNode created = createdBody.length == 0 ? null : mapper.readTree(createdBody);
                id = created == null ? "" : created.path("id").asText("");
            } catch (IOException createFailure) {
                id = findCollectionId(komgaName);
                if (id.isBlank()) throw createFailure;
            }
            if (id.isBlank()) id = findCollectionId(komgaName);
        }
        if (id.isBlank()) throw new IOException("Komga did not return the new collection ID");
        JsonNode details = mapper.readTree(execute(authorized(base + "/api/v1/collections/" + id).get().build()));
        LinkedHashSet<String> seriesIds = new LinkedHashSet<>();
        for (JsonNode existing : details.path("seriesIds")) seriesIds.add(existing.asText());
        if (seriesIds.add(seriesId)) {
            byte[] body = mapper.writeValueAsBytes(Map.of("seriesIds", new ArrayList<>(seriesIds)));
            execute(authorized(base + "/api/v1/collections/" + id)
                    .patch(RequestBody.create(body, MediaType.get("application/json"))).build());
        }
        return id;
    }

    /** Komga's search parameter can omit an existing name containing punctuation; page and compare exactly. */
    private String findCollectionId(String exactName) throws IOException {
        for (int index = 0; index < 10; index++) {
            HttpUrl url = HttpUrl.get(base + "/api/v1/collections").newBuilder()
                    .addQueryParameter("size", "100").addQueryParameter("page", String.valueOf(index)).build();
            JsonNode page = mapper.readTree(execute(authorized(url.toString()).get().build()));
            JsonNode content = page.path("content");
            if (!content.isArray()) throw new IOException("Invalid Komga collection list");
            for (JsonNode collection : content)
                if (exactName.equals(collection.path("name").asText())) return collection.path("id").asText("");
            if (page.path("last").asBoolean(true)) return "";
        }
        throw new IOException("Komga collection list exceeds safe pagination limit");
    }

    public void renameCollection(String id, String name) throws IOException {
        byte[] body = mapper.writeValueAsBytes(Map.of("name", "[Pixiv] " + name));
        execute(authorized(base + "/api/v1/collections/" + id)
                .patch(RequestBody.create(body, MediaType.get("application/json"))).build());
    }

    public void deleteCollection(String id) throws IOException {
        execute(authorized(base + "/api/v1/collections/" + id).delete().build());
    }

    private String findExact(ArchiveTargetConfig target, String relativeDir, String filename,
                             String prefix, String title) throws IOException {
        if (!target.accepts(filename, prefix)) throw new IllegalArgumentException("Unexpected archive filename prefix");
        String libraryId = target.komgaLibraryId();
        String found = null;
        for (String term : List.of(prefix, title, "")) {
            if (term.isEmpty() && found != null) break;
            int pageLimit = term.isEmpty() ? 50 : 10;
            for (int index = 0; index < pageLimit; index++) {
                HttpUrl url = HttpUrl.get(base + "/api/v1/books/list").newBuilder()
                        .addQueryParameter("size", term.isEmpty() ? "100" : "50")
                        .addQueryParameter("page", String.valueOf(index)).build();
                Map<String, Object> filter = new LinkedHashMap<>();
                if (!term.isEmpty()) filter.put("fullTextSearch", term);
                filter.put("condition", Map.of("libraryId", Map.of("operator", "is", "value", libraryId)));
                byte[] json = mapper.writeValueAsBytes(filter);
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
                if (term.isEmpty() && found != null) return found;
                if (page.path("last").asBoolean(true)) break;
                if (index == pageLimit - 1) throw new IOException("Komga search result exceeds safe pagination limit");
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
            if (!response.isSuccessful()) {
                String detail = response.body() == null ? "" : response.body().string();
                if (detail.length() > 300) detail = detail.substring(0, 300);
                throw new IOException("Komga " + request.method() + " " + request.url().encodedPath() +
                        " HTTP " + response.code() + (detail.isBlank() ? "" : ": " + detail));
            }
            return response.body() == null ? new byte[0] : response.body().bytes();
        }
    }
    public record ScanResult(String bookId, String collectionId) { }
    public record BatchBook(String relativeDir, String filename, String prefix, String title,
                            PixivCrawlActivity.Novel metadata) { }
}
