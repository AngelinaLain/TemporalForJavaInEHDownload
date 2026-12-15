package com.checker.service;

import com.checker.manager.collection.PixivCollectionManager;
import com.checker.manager.komga.PixivKomgaManager;
import com.checker.manager.novel.PixivNovelManager;
import com.checker.model.dataobject.PixivCollection;
import com.checker.model.dataobject.PixivNovel;
import com.checker.model.dto.PixivCollectionRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Pixiv 收藏夹服务，负责收藏夹的维护以及与 Komga 收藏的同步。
 *
 * <p>收藏夹重命名与删除会同步到 Komga；已导入作品以书籍维度加入 Komga 收藏。</p>
 */
@Service
public class PixivCollectionService {
    private final PixivCollectionManager collections;
    private final PixivNovelManager novels;
    private final PixivKomgaManager komga;
    /** Komga 库 ID，为空表示使用 Komga 默认库。 */
    private final String libraryId;
    private final PixivNovelLinks links;

    /**
     * 构造收藏夹服务。
     *
     * @param collections 收藏夹数据管理器
     * @param novels      作品数据管理器
     * @param komga       Komga 管理器
     * @param libraryId   Komga 库 ID，可为空
     * @param links       作品链接补全器
     */
    public PixivCollectionService(PixivCollectionManager collections, PixivNovelManager novels,
                                  PixivKomgaManager komga,
                                  @Value("${pixiv.archive.komga-library-id:}") String libraryId,
                                  PixivNovelLinks links) {
        this.collections = collections; this.novels = novels; this.komga = komga;
        this.libraryId = libraryId; this.links = links;
    }

    /**
     * 查询全部收藏夹。
     *
     * @return 收藏夹列表，按名称排序
     */
    public List<PixivCollection> list() { return collections.list(); }

    /**
     * 新增收藏夹。
     *
     * @param request 收藏夹信息
     * @return 新建的收藏夹
     */
    public PixivCollection create(PixivCollectionRequest request) {
        return collections.save(null, request.name(), request.description());
    }

    /**
     * 修改收藏夹，名称变化时同步重命名 Komga 收藏。
     *
     * @param id      收藏夹主键
     * @param request 收藏夹信息
     * @return 修改后的收藏夹
     * @throws IOException 重命名 Komga 收藏失败时抛出
     */
    public PixivCollection update(long id, PixivCollectionRequest request) throws IOException {
        PixivCollection current = collections.get(id);
        if (current.getKomgaCollectionId() != null && !current.getName().equals(request.name().trim()))
            komga.renameCollection(current.getKomgaCollectionId(), request.name().trim());
        return collections.save(id, request.name(), request.description());
    }

    /**
     * 删除收藏夹，已同步时同时删除 Komga 收藏。
     *
     * @param id 收藏夹主键
     * @throws IOException 删除 Komga 收藏失败时抛出
     */
    public void delete(long id) throws IOException {
        PixivCollection current = collections.get(id);
        if (current.getKomgaCollectionId() != null) komga.deleteCollection(current.getKomgaCollectionId());
        collections.delete(id);
    }

    /**
     * 查询收藏夹内的作品。
     *
     * @param id 收藏夹主键
     * @return 作品列表，附带 Pixiv 与 Komga 链接
     */
    public List<PixivNovel> books(long id) { return links.addAll(collections.items(id)); }

    /**
     * 将已导入作品加入收藏夹。
     *
     * <p>已有书籍直接加入 Komga 收藏；后续导入也复用该收藏对应的物理 NAS 目录。</p>
     *
     * @param id       收藏夹主键
     * @param novelIds 作品 ID 列表，数量 1-100，不可重复
     * @throws IllegalArgumentException 作品数量或 ID 非法、作品已在其它收藏夹、作品尚未导入时抛出
     * @throws IOException             同步 Komga 收藏失败时抛出
     */
    public synchronized void addBooks(long id, List<Long> novelIds) throws IOException {
        PixivCollection collection = collections.get(id);
        if (novelIds == null || novelIds.isEmpty() || novelIds.size() > 100)
            throw new IllegalArgumentException("请选择 1–100 本作品");
        List<Long> uniqueIds = novelIds.stream().distinct().toList();
        if (uniqueIds.stream().anyMatch(novelId -> novelId == null || novelId <= 0))
            throw new IllegalArgumentException("Pixiv 作品 ID 非法");
        Map<Long, List<String>> memberships = collections.memberships(uniqueIds);
        Map<Long, PixivNovel> selected = new LinkedHashMap<>();
        for (Long novelId : uniqueIds) {
            List<String> current = memberships.getOrDefault(novelId, List.of());
            if (!current.isEmpty()) throw new IllegalArgumentException(
                    "作品 " + novelId + " 已在收藏夹中（" + String.join(", ", current) + "）");
            PixivNovel novel = novels.get(novelId);
            if (novel == null || !"IMPORTED".equals(novel.getStatus()) ||
                    novel.getKomgaBookId() == null || novel.getKomgaBookId().isBlank())
                throw new IllegalArgumentException("作品尚未导入：" + novelId);
            selected.put(novelId, novel);
        }
        syncMemberships(id, collection, selected, Map.of(), Set.of());
    }

    /** Move up to 100 imported novels into one category, updating Komga and local membership. */
    public synchronized void moveBooks(long id, List<Long> novelIds) throws IOException {
        PixivCollection target = collections.get(id);
        if (novelIds == null || novelIds.isEmpty() || novelIds.size() > 100 ||
                novelIds.stream().anyMatch(novelId -> novelId == null || novelId <= 0))
            throw new IllegalArgumentException("请选择 1–100 本已入库作品");
        List<Long> uniqueIds = novelIds.stream().distinct().toList();
        Map<Long, List<Long>> memberships = collections.membershipIds(uniqueIds);
        Map<Long, PixivNovel> selected = new LinkedHashMap<>();
        Set<Long> previousIds = new LinkedHashSet<>();
        for (Long novelId : uniqueIds) {
            PixivNovel novel = novels.get(novelId);
            if (novel == null || !"IMPORTED".equals(novel.getStatus()) ||
                    novel.getKomgaBookId() == null || novel.getKomgaBookId().isBlank())
                throw new IllegalArgumentException("作品尚未导入：" + novelId);
            selected.put(novelId, novel);
            for (Long previousId : memberships.getOrDefault(novelId, List.of()))
                if (previousId != id) previousIds.add(previousId);
        }
        if (previousIds.isEmpty() && uniqueIds.stream().allMatch(novelId ->
                memberships.getOrDefault(novelId, List.of()).contains(id))) return;

        syncMemberships(id, target, selected, memberships, previousIds);
    }

    private void syncMemberships(long id, PixivCollection target, Map<Long, PixivNovel> selected,
                                 Map<Long, List<Long>> memberships, Set<Long> previousIds) throws IOException {
        // 先校验整个批次及旧合集剩余书目，全部成功后才向 Komga 写入。
        Map<String, String> seriesCache = new HashMap<>();
        Set<String> additions = new LinkedHashSet<>();
        for (PixivNovel novel : selected.values())
            additions.add(seriesId(novel.getKomgaBookId(), seriesCache));
        Map<String, Set<String>> removals = new LinkedHashMap<>();
        List<Long> uniqueIds = List.copyOf(selected.keySet());
        for (Long previousId : previousIds) {
            PixivCollection previous = collections.get(previousId);
            if (previous.getKomgaCollectionId() == null) continue;
            Set<String> remainingSeries = new LinkedHashSet<>();
            for (String bookId : collections.remainingBookIds(previousId, uniqueIds))
                remainingSeries.add(seriesId(bookId, seriesCache));
            Set<String> movedSeries = new LinkedHashSet<>();
            for (Map.Entry<Long, PixivNovel> entry : selected.entrySet()) {
                if (memberships.getOrDefault(entry.getKey(), List.of()).contains(previousId))
                    movedSeries.add(seriesId(entry.getValue().getKomgaBookId(), seriesCache));
            }
            movedSeries.removeAll(remainingSeries);
            if (!movedSeries.isEmpty()) removals.put(previous.getKomgaCollectionId(), movedSeries);
        }
        komga.applyCollectionChanges(target.getName(), additions, removals,
                komgaId -> collections.replaceMemberships(id, selected, komgaId, previousIds));
    }

    private String seriesId(String bookId, Map<String, String> cache) throws IOException {
        String existing = cache.get(bookId);
        if (existing != null) return existing;
        String value = komga.seriesIdForBook(bookId, libraryId);
        cache.put(bookId, value);
        return value;
    }
}
