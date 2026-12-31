package com.checker.service.archive;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.checker.dao.archive.ArchiveSyncReviewMapper;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.archive.SynologyArchiveReader;
import com.checker.model.dataobject.archive.ArchiveSyncReviewEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;

/** 扫描归档目录，为缺失的画廊重建候选记录。 */
@Service
@RequiredArgsConstructor
class ArchiveScanService {
    private final EhGalleriesMapper galleriesMapper;
    private final ArchiveSyncReviewMapper reviewMapper;
    private final SynologyArchiveReader archiveReader;

    void scan(IntConsumer onTotal, Runnable onScanned) throws Exception {
        List<String> archives = archiveReader.listArchives().stream()
                .filter(ArchiveFilenameMatcher::isArchive)
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
        Set<String> exactArchiveNames = new HashSet<>(archives);

        QueryWrapper<EhGalleriesEntity> allGalleryQuery = new QueryWrapper<>();
        allGalleryQuery.isNotNull("filename").ne("filename", "").orderByAsc("gid");
        List<EhGalleriesEntity> allGalleries = galleriesMapper.selectList(allGalleryQuery);
        Set<Long> groupsAlreadyArchived = ArchiveFilenameMatcher.findArchivedGroups(allGalleries, archives);
        for (EhGalleriesEntity gallery : allGalleries) {
            if (gallery.getStoragePath() != null && !gallery.getStoragePath().isBlank()) {
                groupsAlreadyArchived.add(ArchiveFilenameMatcher.canonicalGid(gallery));
            }
        }
        List<EhGalleriesEntity> galleries = allGalleries.stream()
                .filter(gallery -> gallery.getDuplicateOfGid() == null)
                .toList();
        onTotal.accept(galleries.size());

        reviewMapper.delete(new QueryWrapper<>());
        for (EhGalleriesEntity gallery : galleries) {
            String expected = gallery.getFilename();
            if (!exactArchiveNames.contains(expected) && !groupsAlreadyArchived.contains(gallery.getGid())) {
                var match = ArchiveFilenameMatcher.findCandidates(gallery, archives);
                ArchiveSyncReviewEntity review = new ArchiveSyncReviewEntity();
                review.setGid(gallery.getGid());
                review.setTitle(gallery.getTitle());
                review.setExpectedFilename(expected);
                review.setCandidateFilenames(match.filenames());
                review.setSelectedFilename(match.filenames().size() == 1 ? match.filenames().get(0) : null);
                review.setMatchType(match.type());
                review.setStatus("PENDING");
                review.setMessage(match.message());
                reviewMapper.insert(review);
            }
            onScanned.run();
        }
    }
}
