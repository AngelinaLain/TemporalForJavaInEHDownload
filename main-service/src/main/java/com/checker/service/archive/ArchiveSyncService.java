package com.checker.service.archive;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.checker.dao.archive.ArchiveSyncReviewMapper;
import com.checker.manager.archive.SynologyArchiveReader;
import com.checker.model.dataobject.archive.ArchiveSyncReviewEntity;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.checker.service.archive.ArchiveSyncErrors.*;

/** 保持所有任务入口共用同一把锁，统一管理启动互斥和后台进度。 */
@Service
public class ArchiveSyncService {
    private final ArchiveSyncReviewMapper reviewMapper;
    private final SynologyArchiveReader archiveReader;
    private final ArchiveReviewService reviews;
    private final ArchiveScanService scanner;
    private final ArchiveRepairService repairs;
    private final ArchiveCoverMatchService covers;
    private final TaskExecutor executor;
    private final AtomicBoolean scanning = new AtomicBoolean(false);
    private final AtomicBoolean coverMatching = new AtomicBoolean(false);
    private final Set<Long> activeRepairs = ConcurrentHashMap.newKeySet();
    private final AtomicInteger scanned = new AtomicInteger();
    private volatile int total;
    private volatile String scanError;
    private volatile Date scanStartedAt;
    private volatile Date scanFinishedAt;
    private final AtomicInteger coverProcessed = new AtomicInteger();
    private final AtomicInteger coverMatched = new AtomicInteger();
    private final AtomicInteger coverFailed = new AtomicInteger();
    private volatile int coverTotal;
    private volatile Long coverCurrentGid;
    private volatile String coverError;

    public ArchiveSyncService(ArchiveSyncReviewMapper reviewMapper, SynologyArchiveReader archiveReader,
                              ArchiveReviewService reviews, ArchiveScanService scanner,
                              ArchiveRepairService repairs, ArchiveCoverMatchService covers,
                              @Qualifier("backgroundTaskExecutor") TaskExecutor executor) {
        this.reviewMapper = reviewMapper;
        this.archiveReader = archiveReader;
        this.reviews = reviews;
        this.scanner = scanner;
        this.repairs = repairs;
        this.covers = covers;
        this.executor = executor;
    }

    public Map<String, Object> reviews(int page, int size, String status) {
        return reviews.reviews(page, size, status);
    }

    public ArchiveSyncReviewEntity requireReview(Long gid) {
        return reviews.requireReview(gid);
    }

    public Map<String, Long> databaseFilenameOwners() {
        return reviews.databaseFilenameOwners();
    }

    public void markRedownloadStarted(Long gid, String workflowId) {
        reviews.markRedownloadStarted(gid, workflowId);
    }

    public void markRedownloadFailed(Long gid, Throwable failure) {
        reviews.markRedownloadFailed(gid, failure);
    }

    /**
     * 启动差异扫描；与封面比对和文件修复互斥，避免扫描到操作中的半成品。
     *
     * @return 扫描任务的启动结果
     * @throws IllegalStateException 已有封面比对或文件修复在运行时抛出
     */
    public synchronized Map<String, Object> startScan() {
        if (!scanning.compareAndSet(false, true)) {
            throw new IllegalStateException("已有群晖归档同步扫描正在运行");
        }
        if (coverMatching.get()) {
            scanning.set(false);
            throw new IllegalStateException("封面比对正在运行，请等待完成后再重新扫描");
        }
        if (!activeRepairs.isEmpty()) {
            scanning.set(false);
            throw new IllegalStateException("仍有归档正在同步，请等待完成后再重新扫描");
        }
        scanned.set(0);
        total = 0;
        scanError = null;
        scanStartedAt = new Date();
        scanFinishedAt = null;
        try {
            executor.execute(this::scan);
        } catch (RuntimeException failure) {
            scanning.set(false);
            throw failure;
        }
        return scanStatus();
    }

    /**
     * 汇总扫描、封面比对和当前修复数量，供界面轮询任务进度。
     *
     * @return 各任务的进度与计数
     */
    public Map<String, Object> scanStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("running", scanning.get());
        status.put("total", total);
        status.put("scanned", scanned.get());
        status.put("error", scanError);
        status.put("startedAt", scanStartedAt);
        status.put("finishedAt", scanFinishedAt);
        status.put("coverRunning", coverMatching.get());
        status.put("coverTotal", coverTotal);
        status.put("coverProcessed", coverProcessed.get());
        status.put("coverMatched", coverMatched.get());
        status.put("coverFailed", coverFailed.get());
        status.put("coverCurrentGid", coverCurrentGid);
        status.put("coverError", coverError);
        QueryWrapper<ArchiveSyncReviewEntity> pending = new QueryWrapper<>();
        pending.in("status", List.of("PENDING", "FAILED"));
        status.put("reviewCount", reviewMapper.selectCount(pending));
        return status;
    }

    /** 比较数据库文件名与归档目录，为无法直接确认的记录保存可人工选择的候选。 */
    private void scan() {
        try {
            scanner.scan(count -> total = count, scanned::incrementAndGet);
        } catch (Exception failure) {
            scanError = rootMessage(failure);
        } finally {
            scanFinishedAt = new Date();
            scanning.set(false);
        }
    }

    /**
     * 先校验用户选中的归档，再认领审核记录并启动后台修复，避免重复操作同一文件。
     *
     * @param gid 画廊 GID
     * @param requestedFilename 用户选中的归档文件名
     * @return 认领成功后的审核记录
     * @throws IllegalStateException 已有修复任务占用该记录时抛出
     * @throws IllegalArgumentException 归档文件不属于该画廊或不可用时抛出
     */
    public synchronized ArchiveSyncReviewEntity synchronize(Long gid, String requestedFilename) {
        if (scanning.get()) throw new IllegalStateException("扫描进行中，请等待扫描完成后再处理");
        if (coverMatching.get()) throw new IllegalStateException("封面比对进行中，请等待完成后再处理");
        ArchiveSyncReviewEntity review = requireReview(gid);
        if (requestedFilename == null || requestedFilename.isBlank()) {
            throw new IllegalArgumentException("请填写群晖中的原文件名");
        }
        String actualFilename;
        try {
            actualFilename = archiveReader.listArchives().stream()
                    .filter(name -> name.equalsIgnoreCase(requestedFilename.trim()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("群晖中不存在该文件: " + requestedFilename));
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("校验群晖文件失败: " + rootMessage(failure), failure);
        }

        UpdateWrapper<ArchiveSyncReviewEntity> claim = new UpdateWrapper<>();
        claim.eq("gid", gid).in("status", List.of("PENDING", "FAILED"))
                .set("status", "SYNCING").set("selected_filename", actualFilename).set("message", null);
        if (reviewMapper.update(null, claim) != 1) {
            throw new IllegalStateException("该记录正在处理或已经完成");
        }
        activeRepairs.add(gid);
        try {
            executor.execute(() -> repairs.repairArchive(gid, actualFilename, () -> activeRepairs.remove(gid)));
        } catch (RuntimeException failure) {
            activeRepairs.remove(gid);
            ArchiveSyncReviewEntity update = new ArchiveSyncReviewEntity();
            update.setGid(gid);
            update.setStatus("FAILED");
            update.setMessage("无法启动后台同步: " + rootMessage(failure));
            reviewMapper.updateById(update);
            throw failure;
        }
        return reviewMapper.selectById(gid);
    }

    /**
     * 用状态条件原子认领重下记录，防止多次点击或并发任务同时启动同一画廊。
     *
     * @param gid 画廊 GID
     * @return 认领到的审核记录
     * @throws IllegalStateException 记录状态不允许重下时抛出
     */
    public synchronized ArchiveSyncReviewEntity claimRedownload(Long gid) {
        if (scanning.get()) throw new IllegalStateException("扫描进行中，请等待扫描完成后再处理");
        if (coverMatching.get()) throw new IllegalStateException("封面比对进行中，请等待完成后再处理");
        ArchiveSyncReviewEntity review = requireReview(gid);
        UpdateWrapper<ArchiveSyncReviewEntity> claim = new UpdateWrapper<>();
        claim.eq("gid", gid).in("status", List.of("PENDING", "FAILED", "REDOWNLOAD_STARTED"))
                .set("status", "REDOWNLOAD_STARTING").set("message", "正在启动重新下载流程");
        if (reviewMapper.update(null, claim) != 1) {
            throw new IllegalStateException("该记录正在处理或已经完成");
        }
        return review;
    }

    /**
     * 为尚未确认的归档候选启动封面比对，与扫描和文件修复互斥。
     *
     * @param gids 需要比对的画廊 GID，为空表示处理全部候选
     * @return 任务启动结果
     * @throws IllegalStateException 与扫描或文件修复冲突时抛出
     */
    public synchronized Map<String, Object> startCoverMatch(List<Long> gids) {
        if (scanning.get()) throw new IllegalStateException("扫描进行中，请等待扫描完成后再比对封面");
        if (!activeRepairs.isEmpty()) throw new IllegalStateException("仍有归档正在同步，请等待完成后再比对封面");
        if (!coverMatching.compareAndSet(false, true)) throw new IllegalStateException("已有封面比对任务正在运行");
        try {
            QueryWrapper<ArchiveSyncReviewEntity> query = new QueryWrapper<>();
            query.in("status", List.of("PENDING", "FAILED")).isNotNull("candidate_filenames")
                    .ne("candidate_filenames", "[]");
            if (gids != null && !gids.isEmpty()) query.in("gid", gids);
            query.orderByAsc("gid");
            List<Long> targets = reviewMapper.selectList(query).stream()
                    .map(ArchiveSyncReviewEntity::getGid).toList();
            coverTotal = targets.size();
            coverProcessed.set(0);
            coverMatched.set(0);
            coverFailed.set(0);
            coverCurrentGid = null;
            coverError = null;
            if (targets.isEmpty()) throw new IllegalStateException("没有可进行封面比对的候选记录");
            executor.execute(() -> runCoverMatch(targets));
        } catch (RuntimeException failure) {
            coverMatching.set(false);
            throw failure;
        }
        return scanStatus();
    }

    /** 复用同一个归档访问会话逐条比对封面，单条失败只影响该记录的结果。 */
    private void runCoverMatch(List<Long> gids) {
        try (SynologyArchiveReader.ArchiveSession session = archiveReader.openSession()) {
            for (Long gid : gids) {
                coverCurrentGid = gid;
                try {
                    covers.matchCovers(gid, session, coverMatched::incrementAndGet);
                } catch (Exception failure) {
                    coverFailed.incrementAndGet();
                    ArchiveSyncReviewEntity update = new ArchiveSyncReviewEntity();
                    update.setGid(gid);
                    update.setCoverStatus("FAILED");
                    update.setCoverMessage(truncate("封面比对失败: " + rootMessage(failure)));
                    update.setCoverCheckedAt(new Date());
                    reviewMapper.updateById(update);
                } finally {
                    coverProcessed.incrementAndGet();
                }
            }
        } catch (Exception failure) {
            coverError = truncate(rootMessage(failure));
        } finally {
            coverCurrentGid = null;
            coverMatching.set(false);
        }
    }

}
