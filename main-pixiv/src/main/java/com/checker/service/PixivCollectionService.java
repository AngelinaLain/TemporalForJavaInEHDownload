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

@Service
public class PixivCollectionService {
    private final PixivCollectionManager collections;
    private final PixivNovelManager novels;
    private final PixivKomgaManager komga;
    private final String libraryId;
    private final PixivNovelLinks links;

    public PixivCollectionService(PixivCollectionManager collections, PixivNovelManager novels,
                                  PixivKomgaManager komga,
                                  @Value("${pixiv.archive.komga-library-id:}") String libraryId,
                                  PixivNovelLinks links) {
        this.collections = collections; this.novels = novels; this.komga = komga;
        this.libraryId = libraryId; this.links = links;
    }

    public List<PixivCollection> list() { return collections.list(); }
    public PixivCollection create(PixivCollectionRequest request) {
        return collections.save(null, request.name(), request.description());
    }
    public PixivCollection update(long id, PixivCollectionRequest request) throws IOException {
        PixivCollection current = collections.get(id);
        if (current.getKomgaCollectionId() != null && !current.getName().equals(request.name().trim()))
            komga.renameCollection(current.getKomgaCollectionId(), request.name().trim());
        return collections.save(id, request.name(), request.description());
    }
    public void delete(long id) throws IOException {
        PixivCollection current = collections.get(id);
        if (current.getKomgaCollectionId() != null) komga.deleteCollection(current.getKomgaCollectionId());
        collections.delete(id);
    }
    public List<PixivNovel> books(long id) { return links.addAll(collections.items(id)); }

    /** Existing books join the Komga collection; new imports also use its physical NAS directory. */
    public void addBooks(long id, List<Long> novelIds) throws IOException {
        PixivCollection collection = collections.get(id);
        if (novelIds == null || novelIds.isEmpty() || novelIds.size() > 100)
            throw new IllegalArgumentException("Select 1–100 novels");
        List<Long> uniqueIds = novelIds.stream().distinct().toList();
        if (uniqueIds.stream().anyMatch(novelId -> novelId == null || novelId <= 0))
            throw new IllegalArgumentException("Invalid Pixiv novel ID");
        Map<Long, List<String>> memberships = collections.memberships(uniqueIds);
        Map<Long, PixivNovel> selected = new LinkedHashMap<>();
        for (Long novelId : uniqueIds) {
            List<String> current = memberships.getOrDefault(novelId, List.of());
            if (!current.isEmpty()) throw new IllegalArgumentException(
                    "Novel is already in a collection: " + novelId + " (" + String.join(", ", current) + ")");
            PixivNovel novel = novels.get(novelId);
            if (novel == null || !"IMPORTED".equals(novel.getStatus()) || novel.getKomgaBookId() == null)
                throw new IllegalArgumentException("Novel is not imported: " + novelId);
            selected.put(novelId, novel);
        }
        for (PixivNovel novel : selected.values()) {
            String komgaId = komga.ensureCollectionMembership(collection.getName(), novel.getKomgaBookId(), libraryId);
            collections.addExisting(id, novel, komgaId);
        }
    }
}
