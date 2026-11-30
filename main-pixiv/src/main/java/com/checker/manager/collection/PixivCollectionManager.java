package com.checker.manager.collection;

import com.checker.dao.PixivCollectionItemMapper;
import com.checker.dao.PixivCollectionMapper;
import com.checker.model.dataobject.PixivCollection;
import com.checker.model.dataobject.PixivNovel;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class PixivCollectionManager {
    private final PixivCollectionMapper mapper;
    private final PixivCollectionItemMapper items;

    public PixivCollectionManager(PixivCollectionMapper mapper, PixivCollectionItemMapper items) {
        this.mapper = mapper;
        this.items = items;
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
