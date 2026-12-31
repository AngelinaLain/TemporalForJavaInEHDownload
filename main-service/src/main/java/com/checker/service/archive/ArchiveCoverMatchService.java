package com.checker.service.archive;

import com.checker.dao.archive.ArchiveSyncReviewMapper;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.dedupe.PerceptualHash;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.archive.ArchiveCoverFingerprintExtractor;
import com.checker.manager.archive.SynologyArchiveReader;
import com.checker.manager.scraper.GallerySourceClient;
import com.checker.model.dataobject.archive.ArchiveSyncReviewEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.checker.service.archive.ArchiveSyncErrors.*;

/** 比较源封面和候选文件，保存排序与置信度。 */
@Service
@RequiredArgsConstructor
class ArchiveCoverMatchService {
    private static final int COVER_MATCH_THRESHOLD = 72;
    private static final int COVER_MATCH_MARGIN = 6;
    private final EhGalleriesMapper galleriesMapper;
    private final ArchiveSyncReviewMapper reviewMapper;
    private final GallerySourceClient gallerySource;
    private final ArchiveCoverFingerprintExtractor coverExtractor;
    private final ArchiveReviewService reviews;

    /** 比较源封面与候选归档封面，只在分数和领先差距都足够时给出明确推荐。 */
    void matchCovers(Long gid, SynologyArchiveReader.ArchiveSession session, Runnable onMatched) throws Exception {
        ArchiveSyncReviewEntity review = reviews.requireReview(gid);
        EhGalleriesEntity gallery = galleriesMapper.selectById(gid);
        if (gallery == null) throw new IllegalStateException("画廊记录不存在");
        GalleryPageFingerprint source = gallerySource.fetchCover(gid, gallery.getToken(), gallery.getGalleryUrl());
        if (source == null) throw new IOException("EH 页面没有可计算的源封面");
        Map<String, Integer> scores = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        for (String filename : review.getCandidateFilenames()) {
            try {
                GalleryPageFingerprint candidate = session.read(filename,
                        input -> coverExtractor.extract(input, gid, filename));
                scores.put(filename, coverSimilarity(source, candidate));
            } catch (Exception failure) {
                failures.add(filename + ": " + rootMessage(failure));
            }
        }
        if (scores.isEmpty()) {
            throw new IOException(failures.isEmpty() ? "所有候选均没有可用封面" : failures.get(0));
        }
        List<String> ranked = scores.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                        .thenComparing(Map.Entry::getKey, String.CASE_INSENSITIVE_ORDER))
                .map(Map.Entry::getKey).toList();
        Map<String, Integer> rankedScores = new LinkedHashMap<>();
        ranked.forEach(filename -> rankedScores.put(filename, scores.get(filename)));
        int top = rankedScores.get(ranked.get(0));
        int second = ranked.size() > 1 ? rankedScores.get(ranked.get(1)) : 0;
        boolean confident = top >= COVER_MATCH_THRESHOLD && (ranked.size() == 1 || top - second >= COVER_MATCH_MARGIN);

        ArchiveSyncReviewEntity update = new ArchiveSyncReviewEntity();
        update.setGid(gid);
        update.setCandidateFilenames(ranked);
        update.setCoverScores(rankedScores);
        update.setCoverStatus(confident ? "MATCHED" : "AMBIGUOUS");
        update.setCoverCheckedAt(new Date());
        if (confident) {
            update.setSelectedFilename(ranked.get(0));
            update.setCoverMessage("封面最高相似度 " + top + "%（领先 " + (top - second) + " 分），已预选首位候选");
            onMatched.run();
        } else {
            update.setCoverMessage("封面最高相似度 " + top + "%"
                    + (ranked.size() > 1 ? "（与次位相差 " + (top - second) + " 分）" : "") + "，请人工确认");
        }
        if (!failures.isEmpty()) {
            update.setCoverMessage(truncate(update.getCoverMessage() + "；另有 " + failures.size() + " 个候选读取失败"));
        }
        reviewMapper.updateById(update);
    }

    static int coverSimilarity(GalleryPageFingerprint source, GalleryPageFingerprint candidate) {
        if (source == null || candidate == null) return 0;
        int distance = Math.min(
                PerceptualHash.distance(source.getPerceptualHash(), candidate.getPerceptualHash()),
                PerceptualHash.distance(source.getCenterHash(), candidate.getCenterHash()));
        return Math.max(0, Math.min(100, (int) Math.round((64 - distance) * 100D / 64D)));
    }
}
