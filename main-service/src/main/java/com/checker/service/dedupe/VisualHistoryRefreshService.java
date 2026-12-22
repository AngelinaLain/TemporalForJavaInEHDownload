package com.checker.service.dedupe;

import com.checker.dedupe.GalleryVisualMatching;
import com.checker.dao.dedupe.VisualRefreshFailureMapper;
import com.checker.dao.dedupe.VisualRefreshJobMapper;
import com.checker.manager.dedupe.ArchiveVisualFingerprintExtractor;
import com.checker.model.dataobject.dedupe.VisualRefreshFailureEntity;
import com.checker.model.dataobject.dedupe.VisualRefreshJobEntity;
import com.checker.manager.archive.SynologyArchiveReader;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.checker.entity.EhGalleriesEntity;
import com.checker.dao.catalog.EhGalleriesMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** 在后台为历史画廊补算归档页面指纹，记录每项结果并支持失败记录重试。 */
@Service
@Slf4j
public class VisualHistoryRefreshService {
    private final EhGalleriesMapper galleriesMapper;
    private final VisualRefreshJobMapper jobMapper;
    private final VisualRefreshFailureMapper failureMapper;
    private final VisualFingerprintService fingerprintService;
    private final ArchiveVisualFingerprintExtractor extractor;
    private final SynologyArchiveReader archiveReader;
    private final DedupeReviewService reviewService;
    private final TaskExecutor executor;
    private final AtomicBoolean running = new AtomicBoolean(false);

    /**
     * 注入画廊映射器、刷新任务与失败映射器、指纹与归档组件及后台执行器。
     *
     * @param galleriesMapper    画廊映射器
     * @param jobMapper          视觉刷新任务映射器
     * @param failureMapper      视觉刷新失败映射器
     * @param fingerprintService 视觉指纹服务
     * @param extractor          归档视觉指纹提取器
     * @param archiveReader      Synology 归档读取器
     * @param reviewService      去重复核服务
     * @param executor           后台任务执行器
     */
    public VisualHistoryRefreshService(EhGalleriesMapper galleriesMapper,
                                       VisualRefreshJobMapper jobMapper,
                                       VisualRefreshFailureMapper failureMapper,
                                       VisualFingerprintService fingerprintService,
                                       ArchiveVisualFingerprintExtractor extractor,
                                       SynologyArchiveReader archiveReader,
                                       DedupeReviewService reviewService,
                                       @Qualifier("backgroundTaskExecutor") TaskExecutor executor) {
        this.galleriesMapper = galleriesMapper;
        this.jobMapper = jobMapper;
        this.failureMapper = failureMapper;
        this.fingerprintService = fingerprintService;
        this.extractor = extractor;
        this.archiveReader = archiveReader;
        this.reviewService = reviewService;
        this.executor = executor;
    }

    /**
     * 创建历史指纹刷新任务；已有任务运行时不再重复启动。
     *
     * @param force 是否强制刷新已有指纹
     * @return 新建的刷新任务
     * @throws IllegalStateException 已有任务在运行时抛出
     */
    public VisualRefreshJobEntity start(boolean force) {
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("已有视觉指纹刷新任务正在运行");
        }
        VisualRefreshJobEntity job = newJob(force);
        jobMapper.insert(job);
        executor.execute(() -> run(job.getId(), force, null));
        return jobMapper.selectById(job.getId());
    }

    /**
     * 为指定画廊重新创建指纹刷新任务，常用于重试页面中选出的失败项。
     *
     * @param gids 待重试的画廊 GID 列表
     * @return 新建的刷新任务
     * @throws IllegalArgumentException 未选择画廊时抛出
     * @throws IllegalStateException 已有任务在运行时抛出
     */
    public VisualRefreshJobEntity retry(List<Long> gids) {
        if (gids == null || gids.isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个失败画廊");
        }
        List<Long> selectedGids = gids.stream()
                .filter(gid -> gid != null && gid > 0)
                .distinct()
                .toList();
        if (selectedGids.isEmpty()) {
            throw new IllegalArgumentException("请至少选择一个有效 GID");
        }
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("已有视觉指纹刷新任务正在运行");
        }
        VisualRefreshJobEntity job = newJob(false);
        jobMapper.insert(job);
        executor.execute(() -> run(job.getId(), false, Set.copyOf(selectedGids)));
        return jobMapper.selectById(job.getId());
    }

    /**
     * 读取最近一次刷新任务状态。
     *
     * @return 最近一次刷新任务，没有任务时返回 null
     */
    public VisualRefreshJobEntity latest() {
        QueryWrapper<VisualRefreshJobEntity> query = new QueryWrapper<>();
        query.orderByDesc("created_at").last("LIMIT 1");
        VisualRefreshJobEntity latest = jobMapper.selectOne(query);
        if (latest != null && Set.of("QUEUED", "RUNNING").contains(latest.getStatus()) && !running.get()) {
            latest.setStatus("FAILED");
            latest.setCurrentGid(null);
            latest.setFinishedAt(new Date());
            latest.setLastError("服务已重启或任务已中断，请重新执行失败项");
            jobMapper.updateById(latest);
        }
        return latest;
    }

    /**
     * 统计已生成有效指纹的画廊数量。
     *
     * @return 画廊数量
     */
    public long fingerprintedGalleries() {
        return fingerprintService.countIndexes(true);
    }

    public long partialGalleries() {
        return fingerprintService.countIndexes(false);
    }

    public long hashedGalleries() {
        return fingerprintService.countCurrentGalleries();
    }

    /**
     * 按 GID 顺序读取指定刷新任务的失败记录，供界面说明原因或继续重试。
     *
     * @param jobId 刷新任务 ID
     * @return 失败记录列表
     */
    public List<VisualRefreshFailureEntity> failures(String jobId) {
        if (jobId == null) return List.of();
        QueryWrapper<VisualRefreshFailureEntity> query = new QueryWrapper<>();
        query.eq("job_id", jobId).orderByAsc("gid");
        return failureMapper.selectList(query);
    }

    /** 逐本处理任务范围内的画廊，记录成功或失败，并在结束时汇总状态。 */
    private void run(String jobId, boolean force, Set<Long> selectedGids) {
        VisualRefreshJobEntity job = jobMapper.selectById(jobId);
        try {
            QueryWrapper<EhGalleriesEntity> query = new QueryWrapper<>();
            query.isNotNull("filename")
                    .ne("filename", "")
                    .orderByAsc("gid")
                    .isNull(selectedGids == null, "duplicate_of_gid");
            if (selectedGids != null) query.in("gid", selectedGids);
            List<EhGalleriesEntity> all = galleriesMapper.selectList(query);
            List<EhGalleriesEntity> targets;
            if (selectedGids != null) {
                targets = all.stream().filter(gallery -> selectedGids.contains(gallery.getGid())).toList();
                var unavailable = new LinkedHashSet<>(selectedGids);
                targets.forEach(g -> unavailable.remove(g.getGid()));
                for (Long gid : unavailable) {
                    var failure = new VisualRefreshFailureEntity();
                    failure.setJobId(jobId);
                    failure.setGid(gid);
                    failure.setError("画廊不存在或没有归档文件名");
                    failureMapper.insert(failure);
                    job.setLastError("GID " + gid + " 缺少归档文件");
                }
                job.setFailed(unavailable.size());
                job.setProcessed(unavailable.size());
            } else {
                Set<Long> indexed = force ? Set.of() : fingerprintService.indexedGids();
                targets = force ? all : all.stream()
                        .filter(gallery -> !indexed.contains(gallery.getGid()))
                        .toList();
            }
            job.setStatus("RUNNING");
            job.setStartedAt(new Date());
            job.setTotal(targets.size() + job.getFailed());
            jobMapper.updateById(job);
            log.info("视觉指纹刷新开始, jobId: {}, force: {}, total: {}", jobId, force, targets.size());

            try (SynologyArchiveReader.ArchiveSession archiveSession = archiveReader.openSession()) {
                for (EhGalleriesEntity gallery : targets) {
                    job.setCurrentGid(gallery.getGid());
                    try {
                        refreshGallery(archiveSession, gallery, () -> {});
                        job.setSucceeded(job.getSucceeded() + 1);
                    } catch (Exception failure) {
                        String error = truncate(describe(failure));
                        job.setFailed(job.getFailed() + 1);
                        job.setLastError("GID " + gallery.getGid() + ": " + error);
                        log.warn("视觉指纹刷新失败, jobId: {}, GID: {}, storagePath: {}, filename: {}, error: {}",
                                jobId, gallery.getGid(), gallery.getStoragePath(), gallery.getFilename(), error, failure);
                        VisualRefreshFailureEntity persistedFailure = new VisualRefreshFailureEntity();
                        persistedFailure.setJobId(jobId);
                        persistedFailure.setGid(gallery.getGid());
                        persistedFailure.setError(error);
                        failureMapper.insert(persistedFailure);
                    }
                    job.setProcessed(job.getProcessed() + 1);
                    jobMapper.updateById(job);
                }
            }
            job.setStatus(job.getFailed() > 0 ? "COMPLETED_WITH_ERRORS" : "COMPLETED");
            log.info("视觉指纹刷新完成, jobId: {}, status: {}, total: {}, succeeded: {}, failed: {}",
                    jobId, job.getStatus(), job.getTotal(), job.getSucceeded(), job.getFailed());
        } catch (Exception fatal) {
            job.setStatus("FAILED");
            job.setLastError(truncate(describe(fatal)));
            log.error("视觉指纹刷新任务异常终止, jobId: {}", jobId, fatal);
        } finally {
            job.setCurrentGid(null);
            job.setFinishedAt(new Date());
            jobMapper.updateById(job);
            running.set(false);
        }
    }

    public void indexDownloaded(Long gid, Runnable heartbeat) throws Exception {
        var gallery = galleriesMapper.selectById(gid);
        if (gallery == null || gallery.getFilename() == null || gallery.getFilename().isBlank()) {
            throw new IllegalStateException("缺少群晖下载文件名");
        }
        heartbeat.run();
        // Download Station 下载完成时尚未归入合集。
        gallery.setStoragePath("");
        try (var session = archiveReader.openSession()) {
            refreshGallery(session, gallery, heartbeat);
        }
    }

    private void refreshGallery(SynologyArchiveReader.ArchiveSession session,
                                EhGalleriesEntity gallery, Runnable heartbeat) throws Exception {
        var sample = locateSamples(session, gallery);
        int pages = fingerprintService.replace(gallery.getGid(), sample.pages());
        if (pages <= 0) throw new IllegalStateException("归档中没有可解码的采样图片");
        try {
            var index = fingerprintService.generateIndex(gallery, sample, heartbeat);
            if (!index.isComplete()) throw new IllegalStateException("V3 已保留 DINOv2，需补全：" + index.getWarning());
        } finally {
            reviewService.refreshVisualEvidenceForGid(gallery.getGid());
        }
    }

    private ArchiveVisualFingerprintExtractor.Samples locateSamples(SynologyArchiveReader.ArchiveSession archiveSession,
                                                                    EhGalleriesEntity gallery) throws Exception {
        String primaryDirectory = normalizeDirectory(gallery.getStoragePath());
        try {
            return readFingerprints(archiveSession, primaryDirectory, gallery.getFilename(), gallery);
        } catch (NoSuchFileException missingPrimary) {
            LinkedHashSet<String> fallbackDirectories = new LinkedHashSet<>();
            fallbackDirectories.add(normalizeDirectory(gallery.getSeriesCleanupPath()));
            fallbackDirectories.add("");
            fallbackDirectories.remove(primaryDirectory);

            for (String directory : fallbackDirectories) {
                Optional<String> resolved = SynologyArchiveReader.selectSeriesArchive(
                        gallery.getFilename(),
                        gallery.getGid(),
                        archiveSession.listArchives(directory));

                if (resolved.isEmpty()) continue;

                log.warn(
                        "视觉指纹使用 GID 回退归档, GID: {}, recordedPath: {}, actualPath: {}, filename: {}",
                        gallery.getGid(),
                        primaryDirectory,
                        directory,
                        resolved.get());

                return readFingerprints(archiveSession, directory, resolved.get(), gallery);
            }

            throw new IOException("归档位置已失效且回退查找失败（记录目录: "
                    + displayDirectory(primaryDirectory) + "，文件: " + gallery.getFilename()
                    + "，已检查旧文件目录和归档根目录）", missingPrimary);
        }
    }

    /** 复用任务级归档连接读取指纹，减少批量刷新时的反复建连。 */
    private ArchiveVisualFingerprintExtractor.Samples readFingerprints(SynologyArchiveReader.ArchiveSession archiveSession,
                                 String directory, String filename,
                                 EhGalleriesEntity gallery) throws Exception {
        return archiveSession.read(directory, filename,
                input -> extractor.capture(input, gallery.getGid(), gallery.getPageCount()));
    }

    private static String normalizeDirectory(String value) {
        return value == null ? "" : value.trim().replace('\\', '/');
    }

    private static String displayDirectory(String value) {
        return value == null || value.isBlank() ? "<归档根目录>" : value;
    }

    private static String describe(Throwable failure) {
        if (failure == null) return "unknown";
        String message = failure.getMessage();
        if (message != null && !message.isBlank()) return message;
        Throwable cause = failure.getCause();
        if (cause != null && cause != failure) return describe(cause);
        return failure.getClass().getSimpleName();
    }

    private VisualRefreshJobEntity newJob(boolean force) {
        VisualRefreshJobEntity job = new VisualRefreshJobEntity();
        job.setId(UUID.randomUUID().toString());
        job.setStatus("QUEUED");
        job.setForceRefresh(force);
        job.setAlgorithmVersion(GalleryVisualMatching.ALGORITHM_VERSION);
        job.setTotal(0);
        job.setProcessed(0);
        job.setSucceeded(0);
        job.setFailed(0);
        return job;
    }

    private String truncate(String value) {
        if (value == null) return "unknown";
        return value.length() <= 950 ? value : value.substring(0, 950);
    }
}
