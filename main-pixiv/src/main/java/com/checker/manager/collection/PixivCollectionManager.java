package com.checker.manager.collection;

import com.checker.dao.PixivCollectionItemMapper;
import com.checker.dao.PixivCollectionMapper;
import com.checker.model.dataobject.PixivCollection;
import com.checker.model.dataobject.PixivNovel;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;

/**
 * Pixiv 合集管理器，负责合集的增删查、合集内作品清单与导入结果的记录。
 */
@Component
public class PixivCollectionManager {
    /** 合集主表访问器。 */
    private final PixivCollectionMapper mapper;
    /** 合集明细访问器。 */
    private final PixivCollectionItemMapper items;
    /** JDBC 模板，用于按作品 ID 批量查询所属合集。 */
    private final JdbcTemplate jdbc;

    /**
     * 构造合集管理器。
     *
     * @param mapper 合集主表访问器
     * @param items  合集明细访问器
     * @param jdbc   JDBC 模板
     */
    public PixivCollectionManager(PixivCollectionMapper mapper, PixivCollectionItemMapper items, JdbcTemplate jdbc) {
        this.mapper = mapper;
        this.items = items;
        this.jdbc = jdbc;
    }

    /**
     * 列出全部合集，并附带作品数量。
     *
     * @return 合集列表，按名称排序
     */
    public List<PixivCollection> list() { return mapper.listWithCounts(); }

    /**
     * 按 ID 查询合集，不存在即报错。
     *
     * @param id 合集 ID
     * @return 合集实体
     * @throws IllegalArgumentException 合集不存在时抛出
     */
    public PixivCollection get(long id) {
        PixivCollection collection = mapper.selectById(id);
        if (collection == null) throw new IllegalArgumentException("Pixiv 合集不存在");
        return collection;
    }

    /**
     * 新建或更新合集，名称会做长度与非法字符校验。
     *
     * @param id          合集 ID，{@code null} 表示新建
     * @param name        合集名称，去除首尾空白后长度 1~120
     * @param description 合集描述，可为 {@code null}，最长 1000 字符
     * @return 保存后的合集实体
     * @throws IllegalArgumentException 名称为空、超长或含非法字符，描述超长，或名称重复时抛出
     */
    public PixivCollection save(Long id, String name, String description) {
        if (name == null) throw new IllegalArgumentException("Pixiv 合集名称非法");
        name = name.trim();
        if (name.isBlank() || name.length() > 120 || name.matches(".*[<>:\"/\\\\|?*\\p{Cntrl}].*")
                || name.endsWith(".")) throw new IllegalArgumentException("Pixiv 合集名称非法");
        if (description != null && description.length() > 1000) throw new IllegalArgumentException("合集描述过长");
        PixivCollection collection = id == null ? new PixivCollection() : get(id);
        collection.setName(name);
        collection.setDescription(description == null ? "" : description.trim());
        try {
            if (id == null) mapper.insert(collection); else mapper.updateById(collection);
        } catch (DuplicateKeyException duplicate) {
            throw new IllegalArgumentException("Pixiv 合集名称已存在", duplicate);
        }
        return collection;
    }

    /**
     * 列出合集内的作品，合集不存在时先报错。
     *
     * @param id 合集 ID
     * @return 合集内作品列表
     * @throws IllegalArgumentException 合集不存在时抛出
     */
    public List<PixivNovel> items(long id) { get(id); return items.listNovels(id); }

    /**
     * 批量查询作品所属的合集名称。
     *
     * @param novelIds 作品 ID 列表，可为空
     * @return 作品 ID 到合集名列表的映射，无归属的作品不会出现
     */
    public Map<Long, List<String>> memberships(List<Long> novelIds) {
        if (novelIds == null || novelIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(novelIds.size(), "?"));
        List<Membership> rows = jdbc.query("SELECT i.novel_id, c.name FROM pixiv_collection_items i " +
                "JOIN pixiv_collections c ON c.id=i.collection_id WHERE i.novel_id IN (" + placeholders +
                ") ORDER BY c.name", (rs, row) -> new Membership(rs.getLong(1), rs.getString(2)), novelIds.toArray());
        Map<Long, List<String>> result = new HashMap<>();
        for (Membership row : rows) result.computeIfAbsent(row.novelId(), ignored -> new ArrayList<>()).add(row.name());
        return result;
    }

    /** Collection IDs are used when moving existing gallery books to another category. */
    public Map<Long, List<Long>> membershipIds(List<Long> novelIds) {
        if (novelIds == null || novelIds.isEmpty()) return Map.of();
        String placeholders = String.join(",", Collections.nCopies(novelIds.size(), "?"));
        List<long[]> rows = jdbc.query("SELECT novel_id, collection_id FROM pixiv_collection_items " +
                "WHERE novel_id IN (" + placeholders + ")", (rs, row) -> new long[]{rs.getLong(1), rs.getLong(2)},
                novelIds.toArray());
        Map<Long, List<Long>> result = new HashMap<>();
        for (long[] row : rows) result.computeIfAbsent(row[0], ignored -> new ArrayList<>()).add(row[1]);
        return result;
    }

    /** Books still assigned to an old category after the selected novels are moved. */
    public List<String> remainingBookIds(long collectionId, List<Long> movingNovelIds) {
        String placeholders = String.join(",", Collections.nCopies(movingNovelIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(collectionId);
        args.addAll(movingNovelIds);
        return jdbc.queryForList("SELECT DISTINCT komga_book_id FROM pixiv_collection_items " +
                "WHERE collection_id=? AND novel_id NOT IN (" + placeholders + ") " +
                "AND komga_book_id IS NOT NULL AND komga_book_id<>''", String.class, args.toArray());
    }

    /** Apply the local part of a category change atomically after Komga has accepted it. */
    @Transactional
    public void replaceMemberships(long targetId, Map<Long, PixivNovel> novels, String komgaCollectionId,
                                   Set<Long> previousIds) {
        mapper.setKomgaId(targetId, komgaCollectionId);
        for (PixivNovel novel : novels.values()) {
            items.upsert(targetId, novel.getNovelId(), novel.getSeriesId(),
                    novel.getKomgaBookId(), novel.getArchivePath());
        }
        if (previousIds.isEmpty()) return;
        String placeholders = String.join(",", Collections.nCopies(novels.size(), "?"));
        List<Object> args = new ArrayList<>();
        for (Long oldId : previousIds) {
            args.clear();
            args.add(oldId);
            args.addAll(novels.keySet());
            jdbc.update("DELETE FROM pixiv_collection_items WHERE collection_id=? AND novel_id IN (" +
                    placeholders + ")", args.toArray());
        }
    }

    /**
     * 作品与所属合集名称的一行查询结果。
     *
     * @param novelId 作品 ID
     * @param name    合集名称
     */
    private record Membership(long novelId, String name) { }

    /**
     * 记录一次归档导入：把作品加入合集，并回填 Komga 合集 ID。
     *
     * @param collectionId     合集 ID
     * @param novelIds         本次导入的作品 ID 列表
     * @param seriesId         系列 ID，非系列作品为 {@code null}
     * @param bookId           Komga 书目 ID
     * @param path             EPUB 相对路径
     * @param komgaCollectionId Komga 合集 ID，可为 {@code null}
     */
    public void recordImport(long collectionId, List<Long> novelIds, Long seriesId, String bookId,
                             String path, String komgaCollectionId) {
        if (komgaCollectionId != null) mapper.setKomgaId(collectionId, komgaCollectionId);
        for (Long novelId : novelIds) items.upsert(collectionId, novelId, seriesId, bookId, path);
    }

    /**
     * 把已存在的作品直接加入合集，并回填 Komga 合集 ID。
     *
     * @param collectionId     合集 ID
     * @param novel           已入库的作品
     * @param komgaCollectionId Komga 合集 ID
     */
    public void addExisting(long collectionId, PixivNovel novel, String komgaCollectionId) {
        mapper.setKomgaId(collectionId, komgaCollectionId);
        items.upsert(collectionId, novel.getNovelId(), novel.getSeriesId(),
                novel.getKomgaBookId(), novel.getArchivePath());
    }

    /**
     * 删除合集，明细由数据库级联清理。
     *
     * @param id 合集 ID
     * @throws IllegalArgumentException 合集不存在时抛出
     */
    public void delete(long id) {
        get(id);
        mapper.deleteById(id);
    }
}
