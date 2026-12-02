package com.checker.manager.collection;

import com.checker.dao.PixivCollectionItemMapper;
import com.checker.dao.PixivCollectionMapper;
import com.checker.model.dataobject.PixivCollection;
import com.checker.model.dataobject.PixivNovel;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Collections;

@Component
public class PixivCollectionManager {
    private final PixivCollectionMapper mapper;
    private final PixivCollectionItemMapper items;
    private final JdbcTemplate jdbc;

    public PixivCollectionManager(PixivCollectionMapper mapper, PixivCollectionItemMapper items, JdbcTemplate jdbc) {
        this.mapper = mapper;
        this.items = items;
        this.jdbc = jdbc;
    }

    public List<PixivCollection> list() { return mapper.listWithCounts(); }

    public PixivCollection get(long id) {
        PixivCollection collection = mapper.selectById(id);
        if (collection == null) throw new IllegalArgumentException("Pixiv collection not found");
        return collection;
    }

    public PixivCollection save(Long id, String name, String description) {
        if (name == null) throw new IllegalArgumentException("Invalid Pixiv collection name");
        name = name.trim();
        if (name.isBlank() || name.length() > 120 || name.matches(".*[<>:\"/\\\\|?*\\p{Cntrl}].*")
                || name.endsWith(".")) throw new IllegalArgumentException("Invalid Pixiv collection name");
        if (description != null && description.length() > 1000) throw new IllegalArgumentException("Description too long");
        PixivCollection collection = id == null ? new PixivCollection() : get(id);
        collection.setName(name);
        collection.setDescription(description == null ? "" : description.trim());
        try {
            if (id == null) mapper.insert(collection); else mapper.updateById(collection);
        } catch (DuplicateKeyException duplicate) {
            throw new IllegalArgumentException("Pixiv collection name already exists", duplicate);
        }
        return collection;
    }

    public List<PixivNovel> items(long id) { get(id); return items.listNovels(id); }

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

    private record Membership(long novelId, String name) { }

    public void recordImport(long collectionId, List<Long> novelIds, Long seriesId, String bookId,
                             String path, String komgaCollectionId) {
        if (komgaCollectionId != null) mapper.setKomgaId(collectionId, komgaCollectionId);
        for (Long novelId : novelIds) items.upsert(collectionId, novelId, seriesId, bookId, path);
    }

    public void addExisting(long collectionId, PixivNovel novel, String komgaCollectionId) {
        mapper.setKomgaId(collectionId, komgaCollectionId);
        items.upsert(collectionId, novel.getNovelId(), novel.getSeriesId(),
                novel.getKomgaBookId(), novel.getArchivePath());
    }

    public void delete(long id) {
        get(id);
        mapper.deleteById(id);
    }
}
