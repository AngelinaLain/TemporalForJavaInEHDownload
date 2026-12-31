package com.checker.service.dedupe;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.dedupe.DedupeSettings;
import com.checker.dedupe.GalleryDeduplication;
import com.checker.entity.EhGalleriesEntity;
import com.checker.shared.DownloadStatus;

/** 统一写入版本关系与评分依据。自动认领和人工审核分别决定允许的状态迁移。 */
final class DedupeDecision {
    private DedupeDecision() {}

    static void lockCandidateKey(EhGalleriesMapper mapper, String key) {
        mapper.ensureDedupeLock(key);
        mapper.lockDedupeCandidate(key);
    }

    static UpdateWrapper<EhGalleriesEntity> forDownload(EhGalleriesEntity member, EhGalleriesEntity preferred,
                                                        Long claimedGid, DedupeSettings settings) {
        boolean isPreferred = preferred.getGid().equals(member.getGid());
        var update = relation(member, preferred, settings, "候选组首选版本");
        if (claimedGid != null && claimedGid.equals(member.getGid())) {
            update.set("download_status", DownloadStatus.DOWNLOADING.getValue());
        } else if (!isPreferred && hasStatus(member, DownloadStatus.PENDING)) {
            update.set("download_status", DownloadStatus.IGNORED.getValue());
        }
        return update;
    }

    static UpdateWrapper<EhGalleriesEntity> afterReview(EhGalleriesEntity member, EhGalleriesEntity preferred,
                                                       DedupeSettings settings) {
        boolean isPreferred = preferred.getGid().equals(member.getGid());
        var update = relation(member, preferred, settings, "人工审核后的候选组首选版本");
        if (isPreferred && (hasStatus(member, DownloadStatus.REVIEW_REQUIRED)
                || hasStatus(member, DownloadStatus.IGNORED))) {
            update.set("download_status", DownloadStatus.PENDING.getValue());
        } else if (!isPreferred && !isHealthyOrActive(member)) {
            update.set("download_status", DownloadStatus.IGNORED.getValue());
        }
        return update;
    }

    private static UpdateWrapper<EhGalleriesEntity> relation(EhGalleriesEntity member, EhGalleriesEntity preferred,
                                                             DedupeSettings settings, String reason) {
        boolean isPreferred = preferred.getGid().equals(member.getGid());
        GalleryDeduplication.MatchResult match = isPreferred
                ? new GalleryDeduplication.MatchResult(100, reason)
                : GalleryDeduplication.match(preferred, member, settings);
        UpdateWrapper<EhGalleriesEntity> update = new UpdateWrapper<>();
        update.eq("gid", member.getGid())
                .set("duplicate_of_gid", isPreferred ? null : preferred.getGid())
                .set("dedupe_match_score", match.score())
                .set("dedupe_match_reason", match.reason())
                .set("dedupe_algorithm_version", GalleryDeduplication.ALGORITHM_VERSION);
        return update;
    }

    static boolean isHealthyOrActive(EhGalleriesEntity gallery) {
        return isHealthyCompleted(gallery) || hasStatus(gallery, DownloadStatus.DOWNLOADING);
    }

    static boolean isHealthyCompleted(EhGalleriesEntity gallery) {
        return hasStatus(gallery, DownloadStatus.IMPORTED)
                || hasStatus(gallery, DownloadStatus.DOWNLOADED)
                || hasStatus(gallery, DownloadStatus.WAITING_KOMGA)
                || hasStatus(gallery, DownloadStatus.KOMGA_IMPORT_FAILED);
    }

    static boolean hasStatus(EhGalleriesEntity gallery, DownloadStatus status) {
        return gallery != null && (status.getValue().equals(gallery.getDownloadStatus())
                || status.name().equals(gallery.getDownloadStatus()));
    }
}
