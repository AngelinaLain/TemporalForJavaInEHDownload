package com.checker.service.dedupe;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.dedupe.DedupeSettings;
import com.checker.dedupe.GalleryDeduplication;
import com.checker.entity.EhGalleriesEntity;
import com.checker.model.dataobject.dedupe.DedupeReviewEntity;
import com.checker.shared.DownloadStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

import static com.checker.service.dedupe.DedupeDecision.hasStatus;
import static com.checker.service.dedupe.DedupeDecision.isHealthyCompleted;

/** 串行处理同组画廊的下载认领与任务结束后的首选重算。 */
@Service
@Slf4j
@RequiredArgsConstructor
public class GalleryDownloadClaimService {
    private final EhGalleriesMapper galleriesMapper;
    private final DedupeReviewService dedupeReviewService;

    /**
     * 锁住候选组后结合人工审核结果选择首选版本，并在同一事务中认领下载，防止并发重复派发。
     *
     * @param gid 画廊 GID
     * @return 是否成功认领下载
     */
    @Transactional
    public boolean claimGalleryForDownload(Long gid) {
        if (gid == null) return false;
        EhGalleriesEntity requested = galleriesMapper.selectById(gid);
        if (requested == null) return false;

        String candidateKey = requested.getCandidateKey();
        if (candidateKey == null || candidateKey.isBlank()) {
            /* 没有可靠候选特征时只认领当前画廊，并避免覆盖正在处理或已完成的记录。 */
            return markUnidentifiedGalleryDownloading(galleriesMapper.selectGalleryForUpdate(gid));
        }

        DedupeDecision.lockCandidateKey(galleriesMapper, candidateKey);
        requested = galleriesMapper.selectGalleryForUpdate(gid);
        if (requested == null || isUnavailableForClaim(requested)) return false;
        // 本次认领只读取一次参数，审核、待审扩展、聚类和写回分数始终采用同一套标准。
        DedupeSettings settings = dedupeReviewService.settingsSnapshot();
        List<EhGalleriesEntity> bucket = selectByCandidateKey(candidateKey);
        dedupeReviewService.ensureGrayZoneReviews(candidateKey, bucket, settings);
        List<DedupeReviewEntity> reviews = dedupeReviewService.findByCandidateKey(candidateKey);
        Set<Long> heldGids = dedupeReviewService.heldGids(bucket, reviews, settings);
        if (heldGids.contains(gid)) {
            /* 将灰区候选置为待人工审核，已下载或正在下载的健康版本不回退。 */
            markReviewRequired(requested, reviews);
            log.info("🧑‍⚖️ GID {} 存在需人工确认的匹配（审核起点 {} 分，自动门槛 {} 分），等待人工审核",
                    gid, settings.reviewScore(), settings.autoMatchScore());
            return false;
        }
        List<EhGalleriesEntity> available = bucket.stream()
                .filter(item -> !heldGids.contains(item.getGid()))
                .toList();
        List<EhGalleriesEntity> component = componentContaining(available, gid, reviews, settings);
        if (component.isEmpty()) component = List.of(requested);

        // 已有同作品版本正在下载时优先沿用，避免并发父流程重复下载。
        EhGalleriesEntity active = component.stream()
                .filter(item -> !gid.equals(item.getGid()))
                .filter(item -> hasStatus(item, DownloadStatus.DOWNLOADING))
                .max(Comparator.comparingLong(EhGalleriesEntity::getGid))
                .orElse(null);
        if (active != null) {
            /* 统一更新组内首选关系、匹配证据和当前认领状态。 */
            applyDecision(component, active, null, settings);
            /* 记录当前画廊被已有首选替代的原因，并保留其重复版本关系。 */
            markRejectedCandidate(requested, active, settings);
            log.info("🔒 GID {} 与正在下载的 GID {} 匹配，本次不重复派发", gid, active.getGid());
            return false;
        }

        List<EhGalleriesEntity> eligible = component.stream()
                .filter(item -> gid.equals(item.getGid()) || isHealthyOrPending(item))
                .toList();
        EhGalleriesEntity preferred = dedupeReviewService.choosePreferred(
                eligible.isEmpty() ? component : eligible, reviews);
        if (!gid.equals(preferred.getGid())) {
            applyDecision(component, preferred, null, settings);
            markRejectedCandidate(requested, preferred, settings);
            log.info("🔁 GID {} 匹配已有/更优版本 GID {}，跳过下载", gid, preferred.getGid());
            return false;
        }

        applyDecision(component, preferred, gid, settings);
        log.info("✅ GID {} 已原子认领为候选组首选下载版本", gid);
        return true;
    }

    /**
     * 任务结束后重新选择健康的首选版本，优先保留正在下载或已完成的记录。
     *
     * @param candidateKeys 需要重新选主的去重键
     */
    @Transactional
    public void reconcileGalleryDeduplication(List<String> candidateKeys) {
        if (candidateKeys == null || candidateKeys.isEmpty()) return;
        List<String> keys = candidateKeys.stream()
                .filter(key -> key != null && !key.isBlank())
                .distinct()
                .sorted()
                .toList();
        // 固定顺序获取行锁，避免两个批次以不同顺序处理时产生死锁。
        keys.forEach(key -> DedupeDecision.lockCandidateKey(galleriesMapper, key));
        DedupeSettings settings = dedupeReviewService.settingsSnapshot();
        for (String key : keys) {
            List<DedupeReviewEntity> reviews = dedupeReviewService.findByCandidateKey(key);
            List<EhGalleriesEntity> bucket = selectByCandidateKey(key);
            Set<Long> heldGids = dedupeReviewService.heldGids(bucket, reviews, settings);
            List<EhGalleriesEntity> available = bucket.stream()
                    .filter(item -> !heldGids.contains(item.getGid()))
                    .toList();
            for (List<EhGalleriesEntity> component : dedupeReviewService.cluster(available, reviews, settings)) {
                if (component.isEmpty()) continue;
                List<EhGalleriesEntity> active = component.stream()
                        .filter(item -> hasStatus(item, DownloadStatus.DOWNLOADING))
                        .toList();
                List<EhGalleriesEntity> healthy = component.stream()
                        .filter(DedupeDecision::isHealthyCompleted)
                        .toList();
                List<EhGalleriesEntity> pending = component.stream()
                        .filter(item -> hasStatus(item, DownloadStatus.PENDING))
                        .toList();
                List<EhGalleriesEntity> pool = !active.isEmpty() ? active
                        : (!healthy.isEmpty() ? healthy : (!pending.isEmpty() ? pending : component));
                EhGalleriesEntity preferred = dedupeReviewService.choosePreferred(pool, reviews);
                applyDecision(component, preferred, null, settings);
            }
        }
        log.info("🔄 已重新核对 {} 个候选键的首选版本关系", keys.size());
    }

    private boolean isUnavailableForClaim(EhGalleriesEntity gallery) {
        return hasStatus(gallery, DownloadStatus.IMPORTED) || hasStatus(gallery, DownloadStatus.DOWNLOADING)
                || hasStatus(gallery, DownloadStatus.DOWNLOADED) || hasStatus(gallery, DownloadStatus.WAITING_KOMGA)
                || hasStatus(gallery, DownloadStatus.KOMGA_IMPORT_FAILED) || hasStatus(gallery, DownloadStatus.BLOCKED);
    }
    private boolean markUnidentifiedGalleryDownloading(EhGalleriesEntity gallery) {
        if (gallery == null || isUnavailableForClaim(gallery)) return false;
        if (hasStatus(gallery, DownloadStatus.IMPORTED)
                || hasStatus(gallery, DownloadStatus.DOWNLOADING)
                || hasStatus(gallery, DownloadStatus.WAITING_KOMGA)
                || hasStatus(gallery, DownloadStatus.KOMGA_IMPORT_FAILED)
                || hasStatus(gallery, DownloadStatus.BLOCKED)) {
            return false;
        }
        UpdateWrapper<EhGalleriesEntity> update = new UpdateWrapper<>();
        update.eq("gid", gallery.getGid())
                .set("download_status", DownloadStatus.DOWNLOADING.getValue())
                .set("duplicate_of_gid", null)
                .set("dedupe_match_score", null)
                .set("dedupe_match_reason", "元数据不足，未参与自动作品归组");
        return galleriesMapper.update(null, update) == 1;
    }

    private void markReviewRequired(EhGalleriesEntity gallery, List<DedupeReviewEntity> reviews) {
        if (isHealthyCompleted(gallery) || hasStatus(gallery, DownloadStatus.DOWNLOADING)) return;
        DedupeReviewEntity pending = reviews.stream()
                .filter(review -> DedupeReviewService.PENDING.equals(review.getDecision()))
                .filter(review -> gallery.getGid().equals(review.getLeftGid())
                        || gallery.getGid().equals(review.getRightGid()))
                .max(Comparator.comparingInt(DedupeReviewEntity::getMatchScore))
                .orElse(null);
        UpdateWrapper<EhGalleriesEntity> update = new UpdateWrapper<>();
        update.eq("gid", gallery.getGid())
                .set("download_status", DownloadStatus.REVIEW_REQUIRED.getValue())
                .set("duplicate_of_gid", null)
                .set("dedupe_match_score", pending == null ? null : pending.getMatchScore())
                .set("dedupe_match_reason", pending == null
                        ? "候选版本需要人工审核"
                        : "待人工审核：" + pending.getMatchReason());
        galleriesMapper.update(null, update);
    }

    /**
     * 按稳定顺序读取一个候选组，供分组与首选决策使用。
     */
    private List<EhGalleriesEntity> selectByCandidateKey(String candidateKey) {
        QueryWrapper<EhGalleriesEntity> query = new QueryWrapper<>();
        // 持有候选锁后进行当前读，避免可重复读快照遗漏其他事务刚提交的认领。
        query.eq("candidate_key", candidateKey).orderByAsc("gid").last("FOR UPDATE");
        return galleriesMapper.selectList(query);
    }

    /**
     * 结合自动匹配和人工结论，找出目标画廊所属的同作品分组。
     */
    private List<EhGalleriesEntity> componentContaining(List<EhGalleriesEntity> bucket, Long gid,
                                                        List<DedupeReviewEntity> reviews, DedupeSettings settings) {
        return dedupeReviewService.cluster(bucket, reviews, settings).stream()
                .filter(group -> group.stream().anyMatch(item -> gid.equals(item.getGid())))
                .findFirst()
                .orElse(List.of());
    }

    private void applyDecision(List<EhGalleriesEntity> component, EhGalleriesEntity preferred,
                               Long claimedGid, DedupeSettings settings) {
        for (EhGalleriesEntity member : component) {
            galleriesMapper.update(null, DedupeDecision.forDownload(member, preferred, claimedGid, settings));
        }
    }

    private void markRejectedCandidate(EhGalleriesEntity requested, EhGalleriesEntity preferred, DedupeSettings settings) {
        GalleryDeduplication.MatchResult match = GalleryDeduplication.match(preferred, requested, settings);
        UpdateWrapper<EhGalleriesEntity> update = new UpdateWrapper<>();
        update.eq("gid", requested.getGid())
                .set("duplicate_of_gid", preferred.getGid())
                .set("dedupe_match_score", match.score())
                .set("dedupe_match_reason", match.reason())
                .set("dedupe_algorithm_version", GalleryDeduplication.ALGORITHM_VERSION)
                .set("download_status", DownloadStatus.IGNORED.getValue());
        galleriesMapper.update(null, update);
    }

    private boolean isHealthyOrPending(EhGalleriesEntity gallery) {
        return isHealthyCompleted(gallery) || hasStatus(gallery, DownloadStatus.PENDING);
    }
}
