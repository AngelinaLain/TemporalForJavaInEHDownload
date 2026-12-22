package com.checker.service.dedupe;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.checker.dao.dedupe.EmbeddingCodec;
import com.checker.dao.dedupe.GalleryPageEmbeddingMapper;
import com.checker.dao.dedupe.VisualIndexMapper;
import com.checker.dedupe.GalleryVisualMatching;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.ai.AiInternalClient;
import com.checker.manager.dedupe.ArchiveVisualFingerprintExtractor.Samples;
import com.checker.model.dataobject.dedupe.GalleryPageEmbeddingEntity;
import com.checker.model.dataobject.dedupe.VisualIndexEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.util.*;
import java.util.stream.Collectors;

/** 推理在指纹写入事务之外进行。判重只读已经发布的本地索引，不持锁访问 NAS 或 GPU。 */
@Service
@RequiredArgsConstructor
public class VisualIndexService {
    private final VisualIndexMapper indexes;
    private final GalleryPageEmbeddingMapper embeddings;
    private final AiInternalClient ai;
    private final ObjectMapper json;

    public void invalidate(Long gid) {
        indexes.deleteById(gid);
    }

    public VisualIndexEntity generate(EhGalleriesEntity gallery, Samples sample, Runnable heartbeat) throws Exception {
        var result = new ReviewVectors(ai, embeddings, (g, pages) -> sample.images(), heartbeat)
                .index(new ReviewVectors.Side(gallery, sample.pages()));
        if (result.left().isEmpty() || result.left().size() != sample.pages().size()
                || result.left().values().stream().anyMatch(page -> !Integer.valueOf(384).equals(page.getDimensions()))) {
            throw new IllegalStateException("V3 需要全部采样页的 384 维 DINOv2 向量");
        }
        var row = new VisualIndexEntity();
        row.setGid(gallery.getGid());
        row.setAlgorithmVersion(GalleryVisualMatching.ALGORITHM_VERSION);
        row.setDinoVersion(result.left().values().iterator().next().getModelVersion());
        row.setBackend((String) result.details().get("backend"));
        row.setSampleCount(result.left().size());
        if (result.details().get("leftLabels") != null) {
            String version = (String) result.details().get("clipVersion");
            row.setClipVersion(new ReviewVectors.Model("clip", version, 512).cacheKey());
            row.setLabels(json.writeValueAsString(result.details().get("leftLabels")));
        }
        row.setComplete(result.warnings().isEmpty());
        if (!row.isComplete()) row.setWarning(String.join("。", result.warnings()));
        indexes.publish(row);
        return row;
    }

    public long count(boolean complete) {
        return indexes.selectCount(new QueryWrapper<VisualIndexEntity>()
                .eq("algorithm_version", GalleryVisualMatching.ALGORITHM_VERSION)
                .eq("complete", complete));
    }

    public Map<String, Object> summary(Long gid) {
        var index = indexes.selectById(gid);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("gid", gid);
        if (index == null || index.getAlgorithmVersion() != GalleryVisualMatching.ALGORITHM_VERSION) return result;
        result.put("backend", index.getBackend());
        result.put("dinoVersion", index.getDinoVersion());
        result.put("clipVersion", index.getClipVersion());
        result.put("warning", index.getWarning());
        if (index.getLabels() != null) {
            try {
                result.put("labels", json.readTree(index.getLabels()));
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                result.put("warning", "旧标签无法读取，请重新补全");
            }
        }
        return result;
    }

    /** 一轮补全只查询一次模型状态，GPU 暂不可用时不覆盖已完成的远端索引。 */
    public Set<Long> currentGids() {
        Map<String, Object> status;
        try {
            status = ai.embeddingStatus();
        } catch (RestClientException unavailable) {
            // 保留已有索引，让缺失项仍能生成 V2，并在生成 V3 时逐项记录故障。
            status = Map.of();
        }
        String dino = (String) status.get("dinoVersion");
        String clip = (String) status.get("clipVersion");
        var query = new QueryWrapper<VisualIndexEntity>().select("gid")
                .eq("algorithm_version", GalleryVisualMatching.ALGORITHM_VERSION).eq("complete", true);
        if (dino != null) {
            query.eq("dino_version", new ReviewVectors.Model("dinov2", dino, 384).cacheKey());
            if (clip != null) query.eq("clip_version", new ReviewVectors.Model("clip", clip, 512).cacheKey());
        } else if (!Boolean.TRUE.equals(status.get("remoteEnabled")) && status.get("modelVersion") != null) {
            query.eq("dino_version", status.get("modelVersion"));
        }
        return indexes.selectList(query).stream().map(VisualIndexEntity::getGid).collect(Collectors.toSet());
    }

    public GalleryVisualMatching.Vectors vectors(Long gid, List<GalleryPageFingerprint> hashes) {
        if (hashes.isEmpty()) return null;
        var index = indexes.selectById(gid);
        if (index == null || index.getAlgorithmVersion() != GalleryVisualMatching.ALGORITHM_VERSION
                || index.getSampleCount() != hashes.size()) return null;
        String version = index.getDinoVersion();
        Map<Integer, String> expected = new HashMap<>();
        for (var page : hashes) {
            if (!"ARCHIVE".equals(page.getSource())) return null;
            expected.put(page.getPageIndex(), ReviewVectors.fingerprint(page));
        }
        var rows = embeddings.selectList(new QueryWrapper<GalleryPageEmbeddingEntity>()
                .eq("gid", gid).eq("model_version", version).eq("crop_type", "FULL"));
        Map<Integer,float[]> pages = new HashMap<>();
        for (var row : rows) {
            if (!version.equals(row.getModelVersion()) || !expected.containsKey(row.getPageIndex())
                    || !Objects.equals(expected.get(row.getPageIndex()), row.getSourceFingerprint())
                    || !Integer.valueOf(384).equals(row.getDimensions()) || row.getEmbedding() == null
                    || row.getEmbedding().length != 384 * Float.BYTES) continue;
            pages.put(row.getPageIndex(), EmbeddingCodec.decode(row.getEmbedding(), 384));
        }
        return new GalleryVisualMatching.Vectors(version, pages);
    }
}
