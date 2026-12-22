package com.checker.service.dedupe;

import com.checker.dedupe.PerceptualHash;
import com.checker.dedupe.GalleryVisualMatching;
import com.checker.dedupe.DedupeSettings;
import com.checker.dao.dedupe.GalleryPageHashMapper;
import com.checker.dao.dedupe.VisualMatchMapper;
import com.checker.model.dataobject.dedupe.GalleryPageHashEntity;
import com.checker.model.dataobject.dedupe.VisualMatchEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.dto.GalleryVisualMatch;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.dedupe.ArchiveVisualFingerprintExtractor;
import com.checker.model.dataobject.dedupe.VisualIndexEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 保存和读取画廊页面指纹，比较两本画廊后持久化可复用的视觉匹配证据。 */
@Service
public class VisualFingerprintService {
    private final GalleryPageHashMapper pageHashMapper;
    private final VisualMatchMapper visualMatchMapper;
    private final DedupeSettingsService settingsService;
    private final VisualIndexService indexService;

    /**
     * 注入页哈希映射器、视觉匹配映射器与去重设置服务。
     *
     * @param pageHashMapper    画廊页哈希映射器
     * @param visualMatchMapper 视觉匹配映射器
     * @param settingsService   去重设置服务
     */
    public VisualFingerprintService(GalleryPageHashMapper pageHashMapper, VisualMatchMapper visualMatchMapper,
                                    DedupeSettingsService settingsService, VisualIndexService indexService) {
        this.pageHashMapper = pageHashMapper;
        this.visualMatchMapper = visualMatchMapper;
        this.settingsService = settingsService;
        this.indexService = indexService;
    }

    /**
     * 在事务中替换某画廊当前算法版本的页面指纹；已有归档指纹时不让预览指纹覆盖它。
     *
     * @param gid 画廊 GID
     * @param fingerprints 按页顺序排列的指纹
     * @return 实际写入的指纹数量
     */
    @Transactional
    public int replace(Long gid, List<GalleryPageFingerprint> fingerprints) {
        if (gid == null || fingerprints == null || fingerprints.isEmpty()) return 0;
        boolean incomingPreview = fingerprints.stream().allMatch(item -> "PREVIEW".equals(item.getSource()));
        // 归档页来自实际文件，比源站预览页更完整，因此已有归档证据时保留它。
        if (incomingPreview && hasArchiveFingerprints(gid)) return 0;
        indexService.invalidate(gid);
        QueryWrapper<GalleryPageHashEntity> delete = new QueryWrapper<>();
        delete.eq("gid", gid).eq("algorithm_version", PerceptualHash.ALGORITHM_VERSION);
        pageHashMapper.delete(delete);
        int inserted = 0;
        for (GalleryPageFingerprint fingerprint : fingerprints) {
            if (fingerprint == null || fingerprint.getPerceptualHash() == null || fingerprint.getCenterHash() == null) continue;
            fingerprint.setGid(gid);
            fingerprint.setAlgorithmVersion(PerceptualHash.ALGORITHM_VERSION);
            pageHashMapper.insert(toEntity(fingerprint));
            inserted++;
        }
        return inserted;
    }

    /**
     * 检查画廊是否已有当前算法版本的指纹。
     *
     * @param gid 画廊 GID
     * @return 已有当前版本指纹时返回 true
     */
    public boolean isCurrent(Long gid) {
        QueryWrapper<GalleryPageHashEntity> query = new QueryWrapper<>();
        query.eq("gid", gid).eq("algorithm_version", PerceptualHash.ALGORITHM_VERSION).last("LIMIT 1");
        return pageHashMapper.selectCount(query) > 0;
    }

    /**
     * 检查是否已从真实归档提取过页面指纹，避免把源站预览指纹混用。
     *
     * @param gid 画廊 GID
     * @return 存在归档来源指纹时返回 true
     */
    public boolean hasArchiveFingerprints(Long gid) {
        QueryWrapper<GalleryPageHashEntity> query = new QueryWrapper<>();
        query.eq("gid", gid).eq("algorithm_version", PerceptualHash.ALGORITHM_VERSION)
                .eq("source", "ARCHIVE").last("LIMIT 1");
        return pageHashMapper.selectCount(query) > 0;
    }

    /**
     * 按页顺序读取已保存的指纹，并转换为比较用数据。
     *
     * @param gid 画廊 GID
     * @return 按页顺序排列的指纹
     */
    public List<GalleryPageFingerprint> find(Long gid) {
        QueryWrapper<GalleryPageHashEntity> query = new QueryWrapper<>();
        query.eq("gid", gid).eq("algorithm_version", PerceptualHash.ALGORITHM_VERSION)
                .orderByAsc("page_index");
        return pageHashMapper.selectList(query).stream().map(this::toDto).toList();
    }

    /**
     * 比较两个画廊的页面指纹并保存匹配证据，供选优和人工审核复用。
     *
     * @param firstGid 第一个画廊 GID
     * @param secondGid 第二个画廊 GID
     * @return 匹配结果
     */
    @Transactional
    public GalleryVisualMatch matchAndPersist(Long firstGid, Long secondGid) {
        return matchAndPersist(firstGid, secondGid, settingsService.current());
    }

    /**
     * 调用方可传入本轮参数快照，保证多个画廊对按照同一标准比较。
     *
     * @param firstGid 第一个画廊 GID
     * @param secondGid 第二个画廊 GID
     * @param settings 本轮使用的去重参数
     * @return 匹配结果
     */
    @Transactional
    public GalleryVisualMatch matchAndPersist(Long firstGid, Long secondGid, DedupeSettings settings) {
        long leftGid = Math.min(firstGid, secondGid);
        long rightGid = Math.max(firstGid, secondGid);
        GalleryVisualMatch match = compare(leftGid, rightGid, settings);
        QueryWrapper<VisualMatchEntity> query = new QueryWrapper<>();
        query.eq("left_gid", leftGid).eq("right_gid", rightGid)
                .eq("algorithm_version", match.getAlgorithmVersion());
        VisualMatchEntity entity = visualMatchMapper.selectOne(query);
        if (entity == null) {
            entity = new VisualMatchEntity();
            copy(match, entity);
            visualMatchMapper.insert(entity);
        } else {
            Long id = entity.getId();
            copy(match, entity);
            entity.setId(id);
            visualMatchMapper.updateById(entity);
        }
        return match;
    }

    public GalleryVisualMatch compare(Long leftGid, Long rightGid, DedupeSettings settings) {
        var left = find(leftGid);
        var right = find(rightGid);
        return GalleryVisualMatching.matchV3(leftGid, left, rightGid, right, settings,
                indexService.vectors(leftGid, left), indexService.vectors(rightGid, right));
    }

    /** 同一批抽样页、同一套设置的对照，不访问归档、不创建复核任务。 */
    @Transactional(readOnly = true)
    public Map<String, Object> comparison(long leftGid, long rightGid) {
        var settings = settingsService.current();
        var left = find(leftGid);
        var right = find(rightGid);
        var baseline = GalleryVisualMatching.match(leftGid, left, rightGid, right, settings);
        var current = GalleryVisualMatching.matchV3(leftGid, left, rightGid, right, settings,
                indexService.vectors(leftGid, left), indexService.vectors(rightGid, right));
        return Map.of("baseline", baseline, "current", current, "galleries",
                List.of(indexService.summary(leftGid), indexService.summary(rightGid)));
    }

    /**
     * 统计具有当前算法版本指纹的画廊数量。
     *
     * @return 画廊数量
     */
    public long countCurrentGalleries() {
        return pageHashMapper.countCurrentGalleries(PerceptualHash.ALGORITHM_VERSION);
    }

    public VisualIndexEntity generateIndex(EhGalleriesEntity gallery, ArchiveVisualFingerprintExtractor.Samples sample,
                                           Runnable heartbeat) throws Exception {
        return indexService.generate(gallery, sample, heartbeat);
    }

    public long countIndexes(boolean complete) {
        return indexService.count(complete);
    }

    public Set<Long> indexedGids() {
        return indexService.currentGids();
    }

    private GalleryPageHashEntity toEntity(GalleryPageFingerprint dto) {
        GalleryPageHashEntity entity = new GalleryPageHashEntity();
        entity.setGid(dto.getGid());
        entity.setPageIndex(dto.getPageIndex());
        entity.setPageName(dto.getPageName());
        entity.setSource(dto.getSource());
        entity.setPerceptualHash(dto.getPerceptualHash());
        entity.setCenterHash(dto.getCenterHash());
        entity.setQuality(dto.getQuality());
        entity.setWidth(dto.getWidth());
        entity.setHeight(dto.getHeight());
        entity.setAlgorithmVersion(dto.getAlgorithmVersion());
        return entity;
    }

    private GalleryPageFingerprint toDto(GalleryPageHashEntity entity) {
        return GalleryPageFingerprint.builder()
                .gid(entity.getGid()).pageIndex(entity.getPageIndex()).pageName(entity.getPageName())
                .source(entity.getSource()).perceptualHash(entity.getPerceptualHash())
                .centerHash(entity.getCenterHash()).quality(entity.getQuality())
                .width(entity.getWidth()).height(entity.getHeight())
                .algorithmVersion(entity.getAlgorithmVersion()).build();
    }

    private void copy(GalleryVisualMatch source, VisualMatchEntity target) {
        target.setLeftGid(source.getLeftGid());
        target.setRightGid(source.getRightGid());
        target.setSimilarity(source.getSimilarity());
        target.setMatchedPages(source.getMatchedPages());
        target.setLeftSamples(source.getLeftSamples());
        target.setRightSamples(source.getRightSamples());
        target.setSampleCoverage(source.getSampleCoverage());
        target.setOrderConsistency(source.getOrderConsistency());
        target.setRecommendedGid(source.getRecommendedGid());
        target.setQualityDelta(source.getQualityDelta());
        target.setReason(source.getReason());
        target.setAlgorithmVersion(source.getAlgorithmVersion());
    }
}
