package com.checker.manager.komga;

import com.checker.manager.komga.PixivKomgaManager.CollectionRecoveryException;
import com.fasterxml.jackson.databind.JsonNode;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.RequestBody;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** 维护合集成员及失败补偿，写入仍由管理器统一加锁。 */
final class PixivKomgaCollections {
    private final PixivKomgaHttp client;

    PixivKomgaCollections(PixivKomgaHttp client) {
        this.client = client;
    }

    /** 每个合集至多写一次。远端写入或本地事务失败时，按相反顺序补偿本批次的修改。 */
    String applyCollectionChanges(String name, Set<String> additions,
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
                byte[] body = client.mapper.writeValueAsBytes(Map.of("name", komgaName, "ordered", false,
                        "seriesIds", additions));
                boolean created = false;
                try {
                    byte[] result = client.execute(client.authorized(client.base + "/api/v1/collections")
                            .post(RequestBody.create(body, MediaType.get("application/json"))).build());
                    created = true;
                    target = result.length == 0 ? "" : client.mapper.readTree(result).path("id").asText("");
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

    private record CollectionChange(String id, Set<String> before, Set<String> after) { }

    private Set<String> readSeries(String id) throws IOException {
        JsonNode details = client.mapper.readTree(client.execute(client.authorized(client.base + "/api/v1/collections/" + id).get().build()));
        if (!details.path("seriesIds").isArray()) throw new IOException("Komga 合集缺少系列列表");
        Set<String> series = new LinkedHashSet<>();
        for (JsonNode item : details.path("seriesIds")) series.add(item.asText());
        return series;
    }

    private void writeSeries(String id, Set<String> series) throws IOException {
        byte[] body = client.mapper.writeValueAsBytes(Map.of("seriesIds", series));
        client.execute(client.authorized(client.base + "/api/v1/collections/" + id)
                .patch(RequestBody.create(body, MediaType.get("application/json"))).build());
    }

    void removeCollectionSeries(String collectionId, Set<String> seriesToRemove) throws IOException {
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
            HttpUrl url = HttpUrl.get(client.base + "/api/v1/collections").newBuilder()
                    .addQueryParameter("size", "100").addQueryParameter("page", String.valueOf(index)).build();
            JsonNode page = client.mapper.readTree(client.execute(client.authorized(url.toString()).get().build()));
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
    void renameCollection(String id, String name) throws IOException {
        byte[] body = client.mapper.writeValueAsBytes(Map.of("name", "[Pixiv] " + name));
        client.execute(client.authorized(client.base + "/api/v1/collections/" + id)
                .patch(RequestBody.create(body, MediaType.get("application/json"))).build());
    }

    /**
     * 删除 Komga 合集。
     *
     * @param id Komga 合集 ID
     * @throws IOException 请求失败时抛出
     */
    void deleteCollection(String id) throws IOException {
        client.execute(client.authorized(client.base + "/api/v1/collections/" + id).delete().build());
    }
}
