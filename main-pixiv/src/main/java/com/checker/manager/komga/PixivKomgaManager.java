package com.checker.manager.komga;

import com.checker.archive.ArchiveTargetConfig;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
    private final PixivKomgaHttp client;
    private final PixivKomgaCollections collections;
    private final PixivKomgaIllustrations illustrations;

    /**
     * 构造 Komga 客户端。
     *
     * @param url    Komga 服务地址
     * @param apiKey Komga X-API-Key
     * @param mapper JSON 序列化器
     */
    public PixivKomgaManager(@Value("${pixiv.komga.url:}") String url,
                             @Value("${pixiv.komga.api-key:}") String apiKey, ObjectMapper mapper) {
        client = new PixivKomgaHttp(url, apiKey, mapper);
        collections = new PixivKomgaCollections(client);
        illustrations = new PixivKomgaIllustrations(client);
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
        if (client.base.isBlank() || client.apiKey == null || client.apiKey.isBlank()) throw new IllegalStateException("Komga 未配置");
        Request scan = client.authorized(client.base + "/api/v1/libraries/" + target.komgaLibraryId() + "/scan")
                .post(RequestBody.create(new byte[0])).build();
        client.execute(scan);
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
        if (client.base.isBlank() || client.apiKey == null || client.apiKey.isBlank()) throw new IllegalStateException("Komga 未配置");
        for (BatchBook book : books)
            if (!target.accepts(book.filename(), book.prefix()))
                throw new IllegalArgumentException("归档文件名前缀不符合预期");
        Request scan = client.authorized(client.base + "/api/v1/libraries/" + target.komgaLibraryId() + "/scan")
                .post(RequestBody.create(new byte[0])).build();
        client.execute(scan);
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
        Request scan = client.authorized(client.base + "/api/v1/libraries/" + target.komgaLibraryId() + "/scan")
                .post(RequestBody.create(new byte[0])).build();
        client.execute(scan);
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
        return collections.applyCollectionChanges(name, additions, removals, commit);
    }

    public static class CollectionRecoveryException extends IOException {
        CollectionRecoveryException(List<String> ids, Throwable cause) {
            super("Komga 合集未能完全恢复，请核对合集 ID " + ids, cause);
        }
    }

    public record ReadProgress(int page, int pages, boolean completed) { }

    /** 只读取当前配置账号的阅读进度。 */
    public ReadProgress readProgress(String bookId, String libraryId) throws IOException {
        if (libraryId.isBlank() || client.base.isBlank() || client.apiKey == null || client.apiKey.isBlank())
            throw new IllegalStateException("请先配置 Komga 与 Pixiv 书库");
        var url = HttpUrl.get(client.base + "/api/v1/books/").newBuilder().addPathSegment(bookId).build();
        JsonNode book = client.mapper.readTree(client.execute(client.authorized(url.toString()).get().build()));
        if (book == null || !libraryId.equals(book.path("libraryId").asText())
                || !bookId.equals(book.path("id").asText()) || book.path("deleted").asBoolean())
            throw new IOException("该书不在 Pixiv 书库");
        JsonNode position = book.path("readProgress");
        return new ReadProgress(position.path("page").asInt(), book.path("media").path("pagesCount").asInt(),
                position.path("completed").asBoolean());
    }

    /** 确认书籍属于目标书库后再读取系列编号。 */
    public String seriesIdForBook(String bookId, String libraryId) throws IOException {
        JsonNode book = client.mapper.readTree(client.execute(client.authorized(client.base + "/api/v1/books/" + bookId).get().build()));
        if (!libraryId.equals(book.path("libraryId").asText()))
            throw new IOException("该 Komga 书目不属于目标库");
        String seriesId = book.path("seriesId").asText("");
        if (seriesId.isBlank()) throw new IOException("Komga 书目缺少 Series ID");
        return seriesId;
    }

    /** 只移除旧分类中已无书籍的系列。 */
    public synchronized void removeCollectionSeries(String collectionId, Set<String> seriesToRemove) throws IOException {
        collections.removeCollectionSeries(collectionId, seriesToRemove);
    }

    public void renameCollection(String id, String name) throws IOException {
        collections.renameCollection(id, name);
    }

    public void deleteCollection(String id) throws IOException {
        collections.deleteCollection(id);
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
                HttpUrl url = HttpUrl.get(client.base + "/api/v1/books/list").newBuilder()
                        .addQueryParameter("size", term.isEmpty() ? "100" : "50")
                        .addQueryParameter("page", String.valueOf(index)).build();
                Map<String, Object> filter = new LinkedHashMap<>();
                if (!term.isEmpty()) filter.put("fullTextSearch", term);
                filter.put("condition", Map.of("libraryId", Map.of("operator", "is", "value", libraryId)));
                byte[] json = client.mapper.writeValueAsBytes(filter);
                Request request = client.authorized(url.toString()).post(RequestBody.create(json, MediaType.get("application/json"))).build();
                JsonNode page = client.mapper.readTree(client.execute(request));
                JsonNode content = page.path("content");
                if (!content.isArray()) throw new IOException("Komga 检索结果格式非法");
                for (JsonNode book : content) {
                    if (!libraryId.equals(book.path("libraryId").asText()) || book.path("deleted").asBoolean()) continue;
                    String physical = PixivKomgaHttp.physicalPath(book.path("url").asText(""));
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
        byte[] json = client.mapper.writeValueAsBytes(metadata);
        Request request = client.authorized(client.base + "/api/v1/books/" + id + "/metadata")
                .patch(RequestBody.create(json, MediaType.get("application/json"))).build();
        client.execute(request);
    }

    public record IllustrationBook(String id, String library, String path, long size, JsonNode progress,
                                   JsonNode locator, String media) {}

    /** 按实际书库路径定位阅读副本。 */
    public IllustrationBook illustrationBook(String id, String library) throws IOException {
        return illustrations.illustrationBook(id, library);
    }

    public void confirmIllustrations(IllustrationBook before, long size, byte[] hash) throws Exception {
        illustrations.confirmIllustrations(before, size, hash);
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
