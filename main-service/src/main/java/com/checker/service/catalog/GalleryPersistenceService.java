package com.checker.service.catalog;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.entity.EhGalleriesEntity;
import com.checker.service.dedupe.GalleryDedupeMetadataService;
import com.checker.shared.DownloadStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.Date;
import java.util.List;

/** 保存画廊信息、处理状态与入库确认结果。 */
@Service
@Slf4j
@RequiredArgsConstructor
public class GalleryPersistenceService {
    private final EhGalleriesMapper galleriesMapper;
    private final EhGalleriesService galleriesService;
    private final GalleryDedupeMetadataService metadata;

    /**
     * 补齐插入所需默认值后保存单条画廊。
     *
     * @param gallery 待保存的画廊实体
     */
    public void saveToDatabase(EhGalleriesEntity gallery) {
        normalizeInsertDefaults(gallery);
        boolean isSuccess = galleriesService.saveOrUpdate(gallery);
        if (isSuccess) {
            log.info("✅ 画廊入库/更新成功, GID: {}", gallery.getGid());
        } else {
            log.warn("⚠️ 画廊入库/更新未能正常执行, GID: {}", gallery.getGid());
        }
    }

    /**
     * 原子插入新发现，已有记录只补源站元数据，保留并发任务的状态、归档路径和文件名。
     *
     * @param galleries 待写入的画廊列表
     */
    public void saveGalleriesBatch(List<EhGalleriesEntity> galleries) {
        if (galleries == null || galleries.isEmpty()) return;

        for (EhGalleriesEntity gallery : galleries) {
            if (gallery == null || gallery.getGid() == null) continue;
            normalizeInsertDefaults(gallery);
            if (gallery.getDownloadStatus() == null) gallery.setDownloadStatus(DownloadStatus.PENDING.getValue());
            galleriesMapper.insertDiscoveredGallery(gallery);
        }
        // 仅补充源站信息，保留并发认领状态、归档路径与文件名。
        metadata.updateGalleryDeduplicationMetadata(galleries);
    }
    /**
     * 自定义批量插入会显式写入映射列，不能只依赖数据库默认值。
     * 插入前补齐时间和确认次数，兼容尚未更新默认约束的历史数据库。
     */
    private void normalizeInsertDefaults(EhGalleriesEntity gallery) {
        normalizeInsertDefaults(gallery, new Date());
    }

    private void normalizeInsertDefaults(EhGalleriesEntity gallery, Date now) {
        if (gallery == null) return;
        if (gallery.getCrawledAt() == null) {
            gallery.setCrawledAt(now);
        }
        if (gallery.getUpdatedAt() == null) {
            gallery.setUpdatedAt(now);
        }
        if (gallery.getKomgaConfirmationAttempts() == null) {
            gallery.setKomgaConfirmationAttempts(0);
        }
    }

    /**
     * 只更新指定画廊的处理状态。
     *
     * @param gid 画廊 GID
     * @param status 新的处理状态
     */
    public void updateGalleryStatus(Long gid, String status) {
        EhGalleriesEntity updateEntity = new EhGalleriesEntity();
        updateEntity.setGid(gid);
        updateEntity.setDownloadStatus(status);
        galleriesMapper.updateById(updateEntity);
        log.info("📝 状态更新完成, GID: {}, 新状态: {}", gid, status);
    }

    /**
     * 保存一次入库确认的状态、次数、时间和候选原因，并限制说明长度。
     *
     * @param gid 画廊 GID
     * @param status 入库确认状态
     * @param reason 确认结果的说明，超长会被截断
     * @param candidateBookIds 逗号分隔的候选 Book ID
     */
    public void recordKomgaConfirmation(Long gid, String status, String reason, String candidateBookIds) {
        if (gid == null) return;
        UpdateWrapper<EhGalleriesEntity> update = new UpdateWrapper<>();
        update.eq("gid", gid)
                .set("download_status", status)
                .setSql("komga_confirmation_attempts = COALESCE(komga_confirmation_attempts, 0) + 1")
                .set("komga_last_confirmation_at", new Date())
                .set("komga_confirmation_reason", truncate(reason, 1000))
                .set("komga_candidate_book_ids", truncate(candidateBookIds, 2000));
        galleriesMapper.update(null, update);
        log.info("📝 Komga 确认记录完成, GID: {}, 状态: {}, 原因: {}", gid, status, reason);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) return value;
        return value.substring(0, maxLength);
    }

    /**
     * 读取需要重新下载或补偿入库的记录，供批量重试流程使用。
     *
     * @return 待重试的画廊列表
     */
    public List<EhGalleriesEntity> getFailedGalleries() {
        QueryWrapper<EhGalleriesEntity> queryWrapper = new QueryWrapper<>();
        queryWrapper.in("download_status", DownloadStatus.DOWNLOAD_FAILED.getValue(),
                DownloadStatus.DOWNLOADED.getValue(), DownloadStatus.KOMGA_IMPORT_FAILED.getValue(),
                DownloadStatus.PARTIAL.getValue());
        return galleriesMapper.selectList(queryWrapper);
    }

    /**
     * 读取单条画廊的最新信息，供后续步骤使用。
     *
     * @param gid 画廊 GID
     * @return 画廊实体，不存在时返回 {@code null}
     */
    public EhGalleriesEntity getGalleryById(Long gid) {
        return galleriesMapper.selectById(gid);
    }

    /**
     * 批量读取指定画廊，空范围直接返回，避免无条件查询。
     *
     * @param gids 画廊 GID 列表
     * @return 命中的画廊列表
     */
    public List<EhGalleriesEntity> getGalleriesByIds(List<Long> gids) {
        if (gids == null || gids.isEmpty()) return Collections.emptyList();
        return galleriesMapper.selectBatchIds(gids);
    }

    /**
     * 保存源站估算的归档大小，空参数不覆盖已有值。
     *
     * @param gid 画廊 GID
     * @param sizeMb 归档大小，单位 MB
     */
    public void updateGallerySize(Long gid, Double sizeMb) {
        if (gid == null || sizeMb == null) return;
        EhGalleriesEntity updateEntity = new EhGalleriesEntity();
        updateEntity.setGid(gid);
        updateEntity.setFileSizeMb(sizeMb);
        galleriesMapper.updateById(updateEntity);
        log.info("💾 大小更新完成, GID: {}, 预估大小: {} MB", gid, sizeMb);
    }

    /**
     * 保存有效的生成摘要，空正文不覆盖已有简介。
     *
     * @param gid 画廊 GID
     * @param summary 生成的简介
     */
    public void updateGallerySummary(Long gid, String summary) {
        if (gid == null || summary == null || summary.isBlank()) return;
        // 标题标签生成的简介只填空，避免重试覆盖已审核的正文简介。
        galleriesMapper.update(null, new UpdateWrapper<EhGalleriesEntity>()
                .eq("gid", gid).and(w -> w.isNull("summary").or().eq("summary", ""))
                .set("summary", summary).set("summary_source", "SUMMARY"));
    }
}
