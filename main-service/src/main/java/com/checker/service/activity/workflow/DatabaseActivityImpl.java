package com.checker.service.activity.workflow;

import com.checker.config.workflow.EhWorkflowConfig;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.entity.EhGalleriesEntity;
import com.checker.model.dto.workflow.WorkflowSettings;
import com.checker.service.catalog.GalleryPersistenceService;
import com.checker.service.dedupe.GalleryDedupeMetadataService;
import com.checker.service.dedupe.GalleryDownloadClaimService;
import com.checker.shared.Constants;
import io.temporal.spring.boot.ActivityImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** 保留工作流的活动契约，数据库事务由对应的业务服务管理。 */
@RequiredArgsConstructor
@Component
@ActivityImpl(taskQueues = Constants.TASK_QUEUE)
public class DatabaseActivityImpl implements DatabaseActivity {

    private final GalleryPersistenceService persistence;
    private final GalleryDedupeMetadataService metadata;
    private final GalleryDownloadClaimService claims;
    private final EhWorkflowConfig workflowConfig;

    @Override
    public void saveToDatabase(EhGalleriesEntity gallery) {
        persistence.saveToDatabase(gallery);
    }

    @Override
    public void saveGalleriesBatch(List<EhGalleriesEntity> galleries) {
        persistence.saveGalleriesBatch(galleries);
    }

    @Override
    public void updateGalleryDeduplicationMetadata(List<EhGalleriesEntity> galleries) {
        metadata.updateGalleryDeduplicationMetadata(galleries);
    }

    @Override
    public void backfillGalleryDeduplicationMetadata() {
        metadata.backfillGalleryDeduplicationMetadata();
    }

    @Override
    public List<EhGalleriesEntity> findGalleriesNeedingVisualFingerprint(List<Long> gids) {
        return metadata.findGalleriesNeedingVisualFingerprint(gids);
    }

    @Override
    public void saveGalleryVisualFingerprints(Map<Long, List<GalleryPageFingerprint>> fingerprints) {
        metadata.saveGalleryVisualFingerprints(fingerprints);
    }

    @Override
    public List<EhGalleriesEntity> findPreferredGalleriesByDedupeKeys(List<String> dedupeKeys) {
        return metadata.findPreferredGalleriesByDedupeKeys(dedupeKeys);
    }

    @Override
    public boolean claimGalleryForDownload(Long gid) {
        return claims.claimGalleryForDownload(gid);
    }

    @Override
    public void reconcileGalleryDeduplication(List<String> candidateKeys) {
        claims.reconcileGalleryDeduplication(candidateKeys);
    }

    @Override
    public void updateGalleryStatus(Long gid, String status) {
        persistence.updateGalleryStatus(gid, status);
    }

    @Override
    public void recordKomgaConfirmation(Long gid, String status, String reason, String candidateBookIds) {
        persistence.recordKomgaConfirmation(gid, status, reason, candidateBookIds);
    }

    @Override
    public List<EhGalleriesEntity> getFailedGalleries() {
        return persistence.getFailedGalleries();
    }

    @Override
    public EhGalleriesEntity getGalleryById(Long gid) {
        return persistence.getGalleryById(gid);
    }

    @Override
    public List<EhGalleriesEntity> getGalleriesByIds(List<Long> gids) {
        return persistence.getGalleriesByIds(gids);
    }

    @Override
    public WorkflowSettings loadWorkflowSettings() {
        return WorkflowSettingsFactory.snapshot(workflowConfig);
    }

    @Override
    public void updateGallerySize(Long gid, Double sizeMb) {
        persistence.updateGallerySize(gid, sizeMb);
    }

    @Override
    public void updateGallerySummary(Long gid, String summary) {
        persistence.updateGallerySummary(gid, summary);
    }
}
