package com.checker.service.dedupe;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.dedupe.GalleryDeduplication;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.entity.EhGalleriesEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 维护历史去重特征、视觉指纹和兼容旧工作流的查询。 */
@Service
@Slf4j
@RequiredArgsConstructor
public class GalleryDedupeMetadataService {
    private static final String DEDUPE_BACKFILL_LOCK_KEY = "0000000000000000000000000000000000000000000000000000000000000000";
    private static final int DEDUPE_BACKFILL_BATCH_SIZE = 500;

    private final EhGalleriesMapper galleriesMapper;
    private final VisualFingerprintService visualFingerprintService;

    /**
     * 只为可识别的历史记录回填标题、标签及去重特征，保留其他业务字段。
     *
     * @param galleries 携带标题与标签的候选记录
     */
    public void updateGalleryDeduplicationMetadata(List<EhGalleriesEntity> galleries) {
        if (galleries == null || galleries.isEmpty()) return;

        int updated = 0;
        for (EhGalleriesEntity gallery : galleries) {
            if (gallery == null || gallery.getGid() == null || !GalleryDeduplication.isIdentifiable(gallery)) {
                continue;
            }
            EhGalleriesEntity updateEntity = new EhGalleriesEntity();
            updateEntity.setGid(gallery.getGid());
            updateEntity.setOriginalTitle(gallery.getOriginalTitle());
            updateEntity.setPageCount(gallery.getPageCount());
            updateEntity.setRating(gallery.getRating());
            updateEntity.setTags(gallery.getTags());
            updateEntity.setDedupeKey(gallery.getDedupeKey());
            updateEntity.setCandidateKey(gallery.getCandidateKey());
            updateEntity.setDedupeConfidence(gallery.getDedupeConfidence());
            updateEntity.setDedupeAlgorithmVersion(gallery.getDedupeAlgorithmVersion());
            galleriesMapper.updateById(updateEntity);
            updated++;
        }
        if (updated > 0) {
            log.info("🔖 已回填 {} 条已有画廊的作品指纹", updated);
        }
    }

    /**
     * 持有专用锁后分批补齐旧版候选特征，避免多个采集流程同时执行历史回填。
     */
    @Transactional
    public void backfillGalleryDeduplicationMetadata() {
        /* 多个父流程可能同时启动；用专用锁确保历史回填只由一个事务执行。 */
        /* 确保候选锁记录存在并获取行锁，让同组判断和状态修改串行执行。 */
        DedupeDecision.lockCandidateKey(galleriesMapper, DEDUPE_BACKFILL_LOCK_KEY);
        int updated = 0;
        while (true) {
            QueryWrapper<EhGalleriesEntity> query = new QueryWrapper<>();
            query.isNull("candidate_key")
                    .and(wrapper -> wrapper.isNull("dedupe_algorithm_version")
                            .or().lt("dedupe_algorithm_version", GalleryDeduplication.ALGORITHM_VERSION))
                    .orderByAsc("gid")
                    .last("LIMIT " + DEDUPE_BACKFILL_BATCH_SIZE);
            List<EhGalleriesEntity> batch = galleriesMapper.selectList(query);
            if (batch.isEmpty()) break;

            for (EhGalleriesEntity gallery : batch) {
                GalleryDeduplication.populateIdentity(gallery);
                UpdateWrapper<EhGalleriesEntity> update = new UpdateWrapper<>();
                update.eq("gid", gallery.getGid())
                        .set("dedupe_key", gallery.getDedupeKey())
                        .set("candidate_key", gallery.getCandidateKey())
                        .set("dedupe_confidence", gallery.getDedupeConfidence())
                        .set("dedupe_algorithm_version", GalleryDeduplication.ALGORITHM_VERSION);
                galleriesMapper.update(null, update);
                updated++;
            }
        }
        if (updated > 0) {
            log.info("🔖 已使用去重算法 V{} 回填 {} 条历史画廊", GalleryDeduplication.ALGORITHM_VERSION, updated);
        }
    }

    /**
     * 只找本轮涉及且确有多个版本的候选组，并过滤已有当前版本指纹的记录。
     *
     * @param gids 本轮涉及的去重键对应的画廊 GID 列表
     * @return 仍需生成视觉指纹的画廊
     */
    public List<EhGalleriesEntity> findGalleriesNeedingVisualFingerprint(List<Long> gids) {
        if (gids == null || gids.isEmpty()) return List.of();
        List<String> incomingKeys = galleriesMapper.selectBatchIds(gids).stream()
                .map(EhGalleriesEntity::getCandidateKey)
                .filter(key -> key != null && !key.isBlank())
                .distinct()
                .toList();
        if (incomingKeys.isEmpty()) return List.of();
        QueryWrapper<EhGalleriesEntity> query = new QueryWrapper<>();
        query.in("candidate_key", incomingKeys).orderByAsc("gid");
        List<EhGalleriesEntity> bucketMembers = galleriesMapper.selectList(query);
        Map<String, Long> counts = bucketMembers.stream().collect(java.util.stream.Collectors.groupingBy(
                EhGalleriesEntity::getCandidateKey, java.util.stream.Collectors.counting()));
        // 单例桶无需远程拉取图片；当第二个版本出现时，会同时补算新旧两个版本。
        return bucketMembers.stream()
                .filter(gallery -> counts.getOrDefault(gallery.getCandidateKey(), 0L) > 1)
                .filter(gallery -> !visualFingerprintService.isCurrent(gallery.getGid()))
                .toList();
    }

    /**
     * 将采样结果交给指纹服务保存，统一处理新旧指纹的替换规则。
     *
     * @param fingerprints 以画廊 GID 为键的逐页指纹
     */
    public void saveGalleryVisualFingerprints(Map<Long, List<GalleryPageFingerprint>> fingerprints) {
        if (fingerprints == null || fingerprints.isEmpty()) return;
        int pages = 0;
        for (Map.Entry<Long, List<GalleryPageFingerprint>> entry : fingerprints.entrySet()) {
            pages += visualFingerprintService.replace(entry.getKey(), entry.getValue());
        }
        log.info("🖼️ 已保存 {} 个画廊页面视觉指纹", pages);
    }

    /**
     * 对旧版去重键去重后分批读取首选记录，供旧历史分支继续执行。
     *
     * @param dedupeKeys 旧版去重键列表
     * @return 命中的首选画廊
     */
    public List<EhGalleriesEntity> findPreferredGalleriesByDedupeKeys(List<String> dedupeKeys) {
        if (dedupeKeys == null || dedupeKeys.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> uniqueKeys = dedupeKeys.stream()
                .filter(key -> key != null && !key.isBlank())
                .distinct()
                .toList();
        if (uniqueKeys.isEmpty()) {
            return Collections.emptyList();
        }

        List<EhGalleriesEntity> results = new ArrayList<>();
        final int batchSize = 500;
        for (int offset = 0; offset < uniqueKeys.size(); offset += batchSize) {
            List<String> batch = uniqueKeys.subList(offset, Math.min(offset + batchSize, uniqueKeys.size()));
            QueryWrapper<EhGalleriesEntity> wrapper = new QueryWrapper<>();
            wrapper.in("dedupe_key", batch).isNull("duplicate_of_gid");
            results.addAll(galleriesMapper.selectList(wrapper));
        }
        return results;
    }
}
