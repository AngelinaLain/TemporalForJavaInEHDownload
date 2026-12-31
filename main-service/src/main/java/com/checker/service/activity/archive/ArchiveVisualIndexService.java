package com.checker.service.activity.archive;

import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.dedupe.ArchiveVisualFingerprintExtractor;
import com.checker.service.dedupe.DedupeReviewService;
import com.checker.service.dedupe.VisualFingerprintService;
import io.temporal.client.ActivityCompletionException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;

/** 在上传前采样并刷新审核证据，传播取消信号，其余异常只记录警告。 */
@Component
@Slf4j
@RequiredArgsConstructor
class ArchiveVisualIndexService {
    private final ArchiveVisualFingerprintExtractor visualExtractor;
    private final VisualFingerprintService visualFingerprintService;
    private final DedupeReviewService dedupeReviewService;

    void refresh(Path cbzFile, Long gid, EhGalleriesEntity gallery, Runnable heartbeat) {
        try (java.io.InputStream archiveInput = Files.newInputStream(cbzFile)) {
            var sample = visualExtractor.capture(archiveInput, gid, gallery.getPageCount());
            int visualPages = visualFingerprintService.replace(gid, sample.pages());
            if (visualPages > 0) {
                try {
                    var index = visualFingerprintService.generateIndex(gallery, sample, heartbeat);
                    if (!index.isComplete()) log.warn("GID {} 的 V3 索引需补全: {}", gid, index.getWarning());
                } finally {
                    dedupeReviewService.refreshVisualEvidenceForGid(gid);
                }
                log.info("🖼️ 归档视觉指纹已刷新, GID: {}, 采样页: {}", gid, visualPages);
            }
        } catch (ActivityCompletionException cancelled) {
            throw cancelled;
        } catch (Exception visualFailure) {
            log.warn("归档视觉指纹生成失败，不阻断上传, GID: {}, 原因: {}", gid, visualFailure.getMessage());
        }
    }
}
