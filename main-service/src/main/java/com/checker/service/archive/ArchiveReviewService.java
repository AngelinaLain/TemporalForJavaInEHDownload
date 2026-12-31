package com.checker.service.archive;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.checker.dao.archive.ArchiveSyncReviewMapper;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.entity.EhGalleriesEntity;
import com.checker.model.dataobject.archive.ArchiveSyncReviewEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.checker.service.archive.ArchiveSyncErrors.*;

/** 查询审核记录及文件归属，记录重新下载结果。 */
@Service
@RequiredArgsConstructor
class ArchiveReviewService {
    private final EhGalleriesMapper galleriesMapper;
    private final ArchiveSyncReviewMapper reviewMapper;

    /**
     * 分页读取归档复核记录，并补充候选文件归属和画廊链接。
     *
     * @param page 页码，从 1 开始
     * @param size 每页数量
     * @param status 状态筛选，为空表示全部
     * @return 分页结果，含记录列表与总数
     */
    public Map<String, Object> reviews(int page, int size, String status) {
        QueryWrapper<ArchiveSyncReviewEntity> query = new QueryWrapper<>();
        if ("ACTIVE".equalsIgnoreCase(status)) {
            query.in("status", List.of("PENDING", "SYNCING", "FAILED"));
        } else if (!"ALL".equalsIgnoreCase(status)) {
            query.eq("status", status.toUpperCase(Locale.ROOT));
        }
        query.orderByAsc("status").orderByAsc("match_type").orderByAsc("gid");
        IPage<ArchiveSyncReviewEntity> result = reviewMapper.selectPage(
                new Page<>(Math.max(1, page), Math.min(100, Math.max(1, size))), query);

        Map<String, Long> owners = databaseFilenameOwners();
        List<Long> gids = result.getRecords().stream().map(ArchiveSyncReviewEntity::getGid).toList();
        Map<Long, EhGalleriesEntity> galleries = new HashMap<>();
        if (!gids.isEmpty()) {
            for (EhGalleriesEntity gallery : galleriesMapper.selectBatchIds(gids)) galleries.put(gallery.getGid(), gallery);
        }
        List<Map<String, Object>> records = result.getRecords().stream()
                .map(review -> toView(review, galleries.get(review.getGid()), owners))
                .toList();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("records", records);
        payload.put("total", result.getTotal());
        payload.put("page", result.getCurrent());
        payload.put("size", result.getSize());
        return payload;
    }

    /**
     * 将数据库审核记录转换成页面需要的字段，隐藏不需要对外展示的信息。
     */
    private Map<String, Object> toView(ArchiveSyncReviewEntity review, EhGalleriesEntity gallery,
                                       Map<String, Long> owners) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("gid", review.getGid());
        view.put("title", review.getTitle());
        view.put("expectedFilename", review.getExpectedFilename());
        view.put("selectedFilename", review.getSelectedFilename());
        view.put("matchType", review.getMatchType());
        view.put("status", review.getStatus());
        view.put("message", review.getMessage());
        view.put("coverStatus", review.getCoverStatus());
        view.put("coverMessage", review.getCoverMessage());
        view.put("coverCheckedAt", review.getCoverCheckedAt());
        view.put("galleryUrl", gallery == null ? null : gallery.getGalleryUrl());
        List<Map<String, Object>> candidates = new ArrayList<>();
        if (review.getCandidateFilenames() != null) {
            for (String filename : review.getCandidateFilenames()) {
                Map<String, Object> candidate = new LinkedHashMap<>();
                candidate.put("filename", filename);
                candidate.put("coverScore", review.getCoverScores() == null
                        ? null : review.getCoverScores().get(filename));
                Long owner = owners.get(filename.toLowerCase(Locale.ROOT));
                candidate.put("databaseGid", owner != null && !owner.equals(review.getGid()) ? owner : null);
                candidates.add(candidate);
            }
        }
        view.put("candidates", candidates);
        return view;
    }

    /**
     * 保存已启动的重下工作流标识，让审核页面能说明记录当前交给谁处理。
     *
     * @param gid 画廊 GID
     * @param workflowId 重下工作流 ID
     */
    public void markRedownloadStarted(Long gid, String workflowId) {
        requireReview(gid);
        ArchiveSyncReviewEntity update = new ArchiveSyncReviewEntity();
        update.setGid(gid);
        update.setStatus("REDOWNLOAD_STARTED");
        update.setMessage("已启动重新抓取下载: " + workflowId);
        reviewMapper.updateById(update);
    }

    /**
     * 重下任务未能启动时恢复失败说明，允许之后重新操作。
     *
     * @param gid 画廊 GID
     * @param failure 启动失败的原因
     */
    public void markRedownloadFailed(Long gid, Throwable failure) {
        ArchiveSyncReviewEntity update = new ArchiveSyncReviewEntity();
        update.setGid(gid);
        update.setStatus("FAILED");
        update.setMessage("启动重新下载失败: " + truncate(rootMessage(failure)));
        reviewMapper.updateById(update);
    }

    /**
     * 读取必须存在的同步审核记录，避免对未扫描的画廊直接修复文件。
     *
     * @param gid 画廊 GID
     * @return 审核记录
     * @throws IllegalArgumentException 记录不存在时抛出
     */
    public ArchiveSyncReviewEntity requireReview(Long gid) {
        ArchiveSyncReviewEntity review = gid == null ? null : reviewMapper.selectById(gid);
        if (review == null) throw new IllegalArgumentException("同步审核记录不存在，请先重新扫描");
        return review;
    }

    /**
     * 建立数据库文件名到 GID 的归属表，避免把其他记录已有的文件误当作候选。
     *
     * @return 文件名到画廊 GID 的映射
     */
    public Map<String, Long> databaseFilenameOwners() {
        QueryWrapper<EhGalleriesEntity> query = new QueryWrapper<>();
        query.select("gid", "filename").isNotNull("filename").ne("filename", "");
        Map<String, Long> owners = new HashMap<>();
        for (EhGalleriesEntity gallery : galleriesMapper.selectList(query)) {
            owners.put(gallery.getFilename().toLowerCase(Locale.ROOT), gallery.getGid());
        }
        return owners;
    }
}
