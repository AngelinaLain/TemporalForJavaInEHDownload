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
import java.util.Set;
import java.util.function.Consumer;

/**
 * Pixiv 的 Komga 客户端，负责触发扫描、等待书目入库、确认合集归属与清理。
 *
 * <p>所有操作都限定在配置的 Pixiv 库 ID 内。</p>
 */
@Component
public class PixivKomgaManager {
    /** 调用 Komga 的 HTTP 客户端，单次调用超时 30 秒。 */
    private final OkHttpClient http = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(30)).build();
    /** JSON 序列化器。 */
    private final ObjectMapper mapper;
    /** Komga 服务地址，末尾斜杠已去掉。 */
    private final String base;
    /** Komga X-API-Key。 */
    private final String apiKey;

    /**
     * 构造 Komga 客户端。
     *
     * @param url    Komga 服务地址
     * @param apiKey Komga X-API-Key
     * @param mapper JSON 序列化器
     */
    public PixivKomgaManager(@Value("${pixiv.komga.url:}") String url,
                             @Value("${pixiv.komga.api-key:}") String apiKey, ObjectMapper mapper) {
        this.base = url == null ? "" : url.replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.mapper = mapper;
    }

    /**
     * 扫描单个 EPUB 并等待 Komga 索引完成，再回写元数据并加入合集。
     *
     * @param target         归档目标配置
     * @param relativeDir    文件所在相对目录
     * @param filename       文件名
     * @param prefix         文件名前缀（作品标识）
     * @param title          期望标题
     * @param novel          小说元数据，用于回写标签、作者与简介
     * @param collectionName 合集名，为 {@code null} 时不加入合集
     * @return 书目 ID 与合集 ID
     * @throws IllegalStateException    Komga 未配置时抛出
     * @throws IOException              Komga 10 分钟内未索引到该文件时抛出
     * @throws Exception                扫描请求或元数据写入失败时抛出
     */
    public ScanResult scanAndConfirm(ArchiveTargetConfig target, String relativeDir, String filename,
                                     String prefix, String title, PixivCrawlActivity.Novel novel,
                                     String collectionName) throws Exception {
        if (base.isBlank() || apiKey == null || apiKey.isBlank()) throw new IllegalStateException("Komga 未配置");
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
        throw new IOException("Komga 10 分钟内未索引到该 Pixiv EPUB");
    }

    /**
     * 一次库扫描索引整个系列，避免逐章触发扫描。
     *
     * @param target         归档目标配置
     * @param books          待索引书目
     * @param collectionName 合集名，为 {@code null} 时不加入合集
     * @return 与入参顺序一致的书目 ID 列表（合集 ID 相同）
     * @throws IllegalArgumentException 书目为空或文件名前缀不符合预期时抛出
     * @throws IllegalStateException    Komga 未配置时抛出
     * @throws IOException              Komga 10 分钟内未索引全部章节时抛出
     * @throws Exception                扫描请求或元数据写入失败时抛出
     */
    public List<ScanResult> scanAndConfirmBatch(ArchiveTargetConfig target, List<BatchBook> books,
                                                String collectionName) throws Exception {
        if (books == null || books.isEmpty()) throw new IllegalArgumentException("没有待索引的 Pixiv 书目");
        if (base.isBlank() || apiKey == null || apiKey.isBlank()) throw new IllegalStateException("Komga 未配置");
        for (BatchBook book : books)
            if (!target.accepts(book.filename(), book.prefix()))
                throw new IllegalArgumentException("归档文件名前缀不符合预期");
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
        throw new IOException("Komga 10 分钟内未能索引全部 Pixiv 章节");
    }

    /**
     * 扫描并等待已删除的合并版 EPUB 从 Komga 中消失。
     *
     * @param target      归档目标配置
     * @param relativeDir 文件所在相对目录
     * @param filename    文件名
     * @param prefix      文件名前缀（系列标识）
     * @throws IOException Komga 10 分钟后仍列出该文件时抛出
     * @throws Exception   扫描请求失败时抛出
     */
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
        throw new IOException("Komga 10 分钟后仍列出已删除的合并版 EPUB");
    }

    /**
     * 把书目加入名为 [Pixiv] 前缀的合集，必要时创建合集并补 Series ID。
     *
     * <p>Komga 合集保存的是 Series ID，因此先确认书目属于目标 Pixiv 库。</p>
     *
     * @param name      合集名（不含前缀）
     * @param bookId    书目 ID
     * @param libraryId 期望所属的库 ID
     * @return Komga 合集 ID
     * @throws IOException 书目不属于目标库、缺少 Series ID、创建或查询合集失败时抛出
     */
    public synchronized String ensureCollectionMembership(String name, String bookId, String libraryId) throws IOException {
        return applyCollectionChanges(name, Set.of(seriesIdForBook(bookId, libraryId)), Map.of(), id -> {});
    }

    /** 每个合集至多写一次。远端写入或本地事务失败时，按相反顺序补偿本批次的修改。 */
    public synchronized String applyCollectionChanges(String name, Set<String> additions,
            Map<String, Set<String>> removals, Consumer<String> commit) throws IOException {
        String komgaName = "[Pixiv] " + name;
        String target = findCollectionId(komgaName);
        if (removals.containsKey(target)) throw new IOException("新旧 Komga 合集 ID 冲突");
        List<CollectionChange> changes = new ArrayList<>();
        if (!target.isBlank()) {
            var before = readSeries(target);
            var after = new LinkedHashSet<>(before);
            if (after.addAll(additions)) changes.add(new CollectionChange(target, before, after));
        }
        for (var entry : removals.entrySet()) {
            var before = readSeries(entry.getKey());
            var after = new LinkedHashSet<>(before);
            if (after.removeAll(entry.getValue())) changes.add(new CollectionChange(entry.getKey(), before, after));
        }

        List<CollectionChange> attempted = new ArrayList<>();
        try {
            if (target.isBlank()) {
                byte[] body = mapper.writeValueAsBytes(Map.of("name", komgaName, "ordered", false,
                        "seriesIds", additions));
                boolean created = false;
                try {
                    byte[] result = execute(authorized(base + "/api/v1/collections")
                            .post(RequestBody.create(body, MediaType.get("application/json"))).build());
                    created = true;
                    target = result.length == 0 ? "" : mapper.readTree(result).path("id").asText("");
                } catch (IOException createFailure) {
                    // 并发创建或响应丢失时按精确名称查回，不把归属不明的合集当作可删除的新建项。
                    target = findCollectionId(komgaName);
                    if (target.isBlank()) throw createFailure;
                }
                if (target.isBlank()) target = findCollectionId(komgaName);
                if (target.isBlank()) throw new IOException("Komga 未返回新建合集的 ID，请核对合集");
                if (removals.containsKey(target)) throw new IOException("新旧 Komga 合集 ID 冲突");
                if (created) attempted.add(new CollectionChange(target, null, additions));
                var actual = readSeries(target);
                var after = new LinkedHashSet<>(actual);
                if (after.addAll(additions)) changes.add(0, new CollectionChange(target, actual, after));
            }
            for (CollectionChange change : changes) {
                // 请求超时也可能已经写入，补偿时重新检查实际状态。
                attempted.add(change);
                writeSeries(change.id(), change.after());
            }
            commit.accept(target);
            return target;
        } catch (IOException | RuntimeException failure) {
            List<String> unresolved = new ArrayList<>();
            for (int i = attempted.size() - 1; i >= 0; i--) {
                CollectionChange change = attempted.get(i);
                try {
                    var actual = readSeries(change.id());
                    if (actual.equals(change.before())) continue;
                    if (!actual.equals(change.after())) {
                        unresolved.add(change.id());
                        continue;
                    }
                    if (change.before() == null) deleteCollection(change.id());
                    else writeSeries(change.id(), change.before());
                } catch (IOException | RuntimeException rollback) {
                    failure.addSuppressed(rollback);
                    unresolved.add(change.id());
                }
            }
            if (!unresolved.isEmpty())
                throw new CollectionRecoveryException(unresolved, failure);
            throw failure;
        }
    }

    public static class CollectionRecoveryException extends IOException {
        CollectionRecoveryException(List<String> ids, Throwable cause) {
            super("Komga 合集未能完全恢复，请核对合集 ID " + ids, cause);
        }
    }

    private record CollectionChange(String id, Set<String> before, Set<String> after) { }

    private Set<String> readSeries(String id) throws IOException {
        JsonNode details = mapper.readTree(execute(authorized(base + "/api/v1/collections/" + id).get().build()));
        if (!details.path("seriesIds").isArray()) throw new IOException("Komga 合集缺少系列列表");
        Set<String> series = new LinkedHashSet<>();
        for (JsonNode item : details.path("seriesIds")) series.add(item.asText());
        return series;
    }

    private void writeSeries(String id, Set<String> series) throws IOException {
        byte[] body = mapper.writeValueAsBytes(Map.of("seriesIds", series));
        execute(authorized(base + "/api/v1/collections/" + id)
                .patch(RequestBody.create(body, MediaType.get("application/json"))).build());
    }

    public record ReadProgress(int page, int pages, boolean completed) { }

    /** Only return the configured API user's reading position. */
    public ReadProgress readProgress(String bookId, String libraryId) throws IOException {
        if (libraryId.isBlank() || base.isBlank() || apiKey == null || apiKey.isBlank())
            throw new IllegalStateException("请先配置 Komga 与 Pixiv 书库");
        var url = HttpUrl.get(base + "/api/v1/books/").newBuilder().addPathSegment(bookId).build();
        JsonNode book = mapper.readTree(execute(authorized(url.toString()).get().build()));
        if (book == null || !libraryId.equals(book.path("libraryId").asText())
                || !bookId.equals(book.path("id").asText()) || book.path("deleted").asBoolean())
            throw new IOException("该书不在 Pixiv 书库");
        JsonNode position = book.path("readProgress");
        return new ReadProgress(position.path("page").asInt(), book.path("media").path("pagesCount").asInt(),
                position.path("completed").asBoolean());
    }

    /** Read a book's Komga series after confirming that it belongs to the Pixiv library. */
    public String seriesIdForBook(String bookId, String libraryId) throws IOException {
        JsonNode book = mapper.readTree(execute(authorized(base + "/api/v1/books/" + bookId).get().build()));
        if (!libraryId.equals(book.path("libraryId").asText()))
            throw new IOException("该 Komga 书目不属于目标库");
        String seriesId = book.path("seriesId").asText("");
        if (seriesId.isBlank()) throw new IOException("Komga 书目缺少 Series ID");
        return seriesId;
    }

    /** Remove only series that have no books left in the old Pixiv category. */
    public synchronized void removeCollectionSeries(String collectionId, Set<String> seriesToRemove) throws IOException {
        if (collectionId == null || collectionId.isBlank() || seriesToRemove.isEmpty()) return;
        Set<String> remaining = readSeries(collectionId);
        if (remaining.removeAll(seriesToRemove)) writeSeries(collectionId, remaining);
    }

    /**
     * 按名称分页精确查找合集 ID。
     *
     * <p>Komga 的搜索参数会漏掉含标点的名称，因此改为分页取回后逐条比较。</p>
     *
     * @param exactName 完整合集名
     * @return 合集 ID，未找到时返回空串
     * @throws IOException 合集列表格式非法或分页超出安全上限时抛出
     */
    private String findCollectionId(String exactName) throws IOException {
        for (int index = 0; index < 10; index++) {
            HttpUrl url = HttpUrl.get(base + "/api/v1/collections").newBuilder()
                    .addQueryParameter("size", "100").addQueryParameter("page", String.valueOf(index)).build();
            JsonNode page = mapper.readTree(execute(authorized(url.toString()).get().build()));
            JsonNode content = page.path("content");
            if (!content.isArray()) throw new IOException("Komga 合集列表格式非法");
            for (JsonNode collection : content)
                if (exactName.equals(collection.path("name").asText())) return collection.path("id").asText("");
            if (page.path("last").asBoolean(true)) return "";
        }
        throw new IOException("Komga 合集数量超过安全分页上限");
    }

    /**
     * 重命名 Komga 合集（自动加 [Pixiv] 前缀）。
     *
     * @param id   Komga 合集 ID
     * @param name 新名称（不含前缀）
     * @throws IOException 请求失败时抛出
     */
    public void renameCollection(String id, String name) throws IOException {
        byte[] body = mapper.writeValueAsBytes(Map.of("name", "[Pixiv] " + name));
        execute(authorized(base + "/api/v1/collections/" + id)
                .patch(RequestBody.create(body, MediaType.get("application/json"))).build());
    }

    /**
     * 删除 Komga 合集。
     *
     * @param id Komga 合集 ID
     * @throws IOException 请求失败时抛出
     */
    public void deleteCollection(String id) throws IOException {
        execute(authorized(base + "/api/v1/collections/" + id).delete().build());
    }

    /**
     * 在目标库内按文件名前缀与物理路径精确查找书目。
     *
     * @param target      归档目标配置
     * @param relativeDir 文件所在相对目录
     * @param filename    文件名
     * @param prefix      文件名前缀（作品标识）
     * @param title       作品标题，用于辅助检索
     * @return 书目 ID，未找到时为 {@code null}
     * @throws IllegalArgumentException 文件名前缀不符合预期时抛出
     * @throws IOException              检索结果格式非法、匹配到多个书目或分页超出安全上限时抛出
     */
    private String findExact(ArchiveTargetConfig target, String relativeDir, String filename,
                             String prefix, String title) throws IOException {
        if (!target.accepts(filename, prefix)) throw new IllegalArgumentException("归档文件名前缀不符合预期");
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
                if (!content.isArray()) throw new IOException("Komga 检索结果格式非法");
                for (JsonNode book : content) {
                    if (!libraryId.equals(book.path("libraryId").asText()) || book.path("deleted").asBoolean()) continue;
                    String physical = physicalPath(book.path("url").asText(""));
                    String expected = "/" + relativeDir.replace('\\', '/') + "/" + filename;
                    if (physical == null || !physical.endsWith(expected)) continue;
                    if (found != null && !found.equals(book.path("id").asText())) throw new IOException("Komga 书目匹配到多个结果");
                    found = book.path("id").asText();
                }
                if (term.isEmpty() && found != null) return found;
                if (page.path("last").asBoolean(true)) break;
                if (index == pageLimit - 1) throw new IOException("Komga 检索结果超过安全分页上限");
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

    public record IllustrationBook(String id, String library, String path, long size, JsonNode progress,
                                   JsonNode locator, String media) {}

    /** Resolve the actual reading copy. Collections may have a different directory than the original. */
    public IllustrationBook illustrationBook(String id, String library) throws IOException {
        if (library.isBlank() || !id.matches("[A-Za-z0-9_-]+") || base.isBlank() || apiKey.isBlank())
            throw new IOException("请检查 Komga 配置");
        String root = physicalPath(mapper.readTree(execute(authorized(base + "/api/v1/libraries/" + library)
                .get().build())).path("root").asText());
        if (root == null || root.isBlank()) throw new IOException("未找到 Komga 书库根目录");
        root = root.replaceAll("/+$", "") + "/";
        String url = base + "/api/v1/books/" + id;
        JsonNode book = checkedBook(url, id, library);
        String path = physicalPath(book.path("url").asText());
        if (path == null || !path.startsWith(root)) throw new IOException("Komga 书籍路径与书库不匹配");
        JsonNode progress = book.path("readProgress");
        JsonNode locator = progress.isObject() && !progress.path("completed").asBoolean()
                ? mapper.readTree(execute(authorized(url + "/progression").get().build())) : null;
        return new IllustrationBook(id, library, path.substring(root.length()), book.path("sizeBytes").asLong(),
                progress, locator, book.path("media").path("status").asText());
    }

    private JsonNode checkedBook(String url, String id, String library) throws IOException {
        JsonNode book = mapper.readTree(execute(authorized(url).get().build()));
        if (!id.equals(book.path("id").asText()) || !library.equals(book.path("libraryId").asText())
                || book.path("deleted").asBoolean()) throw new IOException("Komga 书籍不属于此书库");
        return book;
    }

    public void confirmIllustrations(IllustrationBook before, long size, byte[] hash) throws Exception {
        execute(authorized(base + "/api/v1/libraries/" + before.library() + "/scan?deep=true")
                .post(RequestBody.create(new byte[0])).build());
        String url = base + "/api/v1/books/" + before.id();
        for (int i = 0; i < 60; i++) {
            Thread.sleep(3000);
            JsonNode book = checkedBook(url, before.id(), before.library());
            if (book.path("sizeBytes").asLong() != size || !"READY".equals(book.path("media").path("status").asText()))
                continue;
            try (Response response = http.newBuilder().callTimeout(Duration.ofMinutes(3)).followRedirects(false)
                    .build().newCall(authorized(url + "/file").get().build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) throw new IOException("无法校验 Komga 文件");
                var digest = java.security.MessageDigest.getInstance("SHA-256");
                try (var stream = new java.security.DigestInputStream(response.body().byteStream(), digest)) {
                    stream.transferTo(java.io.OutputStream.nullOutputStream());
                }
                if (!java.util.Arrays.equals(hash, digest.digest())) continue;
            }
            JsonNode now = book.path("readProgress");
            // A scan may reset the summary page while retaining the original Readium locator.
            if (before.locator() != null && now.path("page").asInt() == 1
                    && before.progress().path("page").asInt() > 1 && !now.path("completed").asBoolean()
                    && before.progress().path("readDate").equals(now.path("readDate"))) {
                var current = mapper.readTree(execute(authorized(url + "/progression").get().build()));
                if (before.locator().equals(current) && current.isObject() && current.hasNonNull("modified")) {
                    var saved = (com.fasterxml.jackson.databind.node.ObjectNode) current;
                    saved.put("modified", java.time.Instant.parse(saved.get("modified").asText()).plusMillis(1).toString());
                    execute(authorized(url + "/progression").put(RequestBody.create(
                            mapper.writeValueAsBytes(saved), MediaType.get("application/json"))).build());
                }
            }
            return;
        }
        throw new IOException("Komga 尚未完成文件校验");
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
                        " 返回 HTTP " + response.code() + (detail.isBlank() ? "" : "：" + detail));
            }
            return response.body() == null ? new byte[0] : response.body().bytes();
        }
    }
    /**
     * 单个书目的扫描确认结果。
     *
     * @param bookId       Komga 书目 ID
     * @param collectionId Komga 合集 ID，未加入合集时为 {@code null}
     */
    public record ScanResult(String bookId, String collectionId) { }
    /**
     * 批量扫描时的一个待索引书目。
     *
     * @param relativeDir 文件所在相对目录
     * @param filename    文件名
     * @param prefix      文件名前缀（作品标识）
     * @param title       期望标题
     * @param metadata    用于回写元数据的小说
     */
    public record BatchBook(String relativeDir, String filename, String prefix, String title,
                            PixivCrawlActivity.Novel metadata) { }
}
