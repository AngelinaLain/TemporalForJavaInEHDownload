package com.checker.service.archive;

import com.checker.archive.ComicInfoInjector;
import com.checker.archive.ComicInfo;
import com.checker.dao.archive.ArchiveSyncReviewMapper;
import com.checker.manager.archive.ArchiveCoverFingerprintExtractor;
import com.checker.manager.archive.SynologyArchiveReader;
import com.checker.manager.archive.SynologyUploadService;
import com.checker.model.dataobject.archive.ArchiveSyncReviewEntity;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.checker.shared.Constants;
import com.checker.manager.scraper.GallerySourceClient;
import com.checker.dedupe.PerceptualHash;
import com.checker.config.EhNetworkConfig;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.entity.EhGalleriesEntity;
import com.checker.dao.catalog.EhGalleriesMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 扫描群晖归档与数据库的差异，生成待审核候选，并执行改名、元数据修复或重新下载补偿。 */
@Service
public class ArchiveSyncService {
    private static final Pattern LEADING_GID = Pattern.compile("^\\[(\\d+)](?:\\s|$)");
    private static final Pattern EXTENSION = Pattern.compile("(?i)\\.(?:cbz|zip)$");
    private static final int MAX_FUZZY_CANDIDATES = 8;
    private static final int COVER_MATCH_THRESHOLD = 72;
    private static final int COVER_MATCH_MARGIN = 6;
    private static final Set<String> FRAGMENT_STOP_WORDS = Set.of(
            "chinese", "english", "japanese", "translated", "translation", "digital",
            "rewrite", "decensored", "uncensored", "complete", "ongoing");

    private final EhGalleriesMapper galleriesMapper;
    private final ArchiveSyncReviewMapper reviewMapper;
    private final SynologyArchiveReader archiveReader;
    private final SynologyUploadService uploadService;
    private final EhNetworkConfig networkConfig;
    private final GallerySourceClient gallerySource;
    private final ArchiveCoverFingerprintExtractor coverExtractor;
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

    /**
     * 注入存档同步所需的映射器、归档读写组件与后台执行器。
     *
     * @param galleriesMapper 画廊映射器
     * @param reviewMapper    存档同步复核映射器
     * @param archiveReader   Synology 归档读取器
     * @param uploadService   Synology 上传服务
     * @param networkConfig   网络配置
     * @param gallerySource   画廊来源客户端
     * @param coverExtractor  封面指纹提取器
     * @param executor        后台任务执行器
     */
    public ArchiveSyncService(EhGalleriesMapper galleriesMapper,
                              ArchiveSyncReviewMapper reviewMapper,
                              SynologyArchiveReader archiveReader,
                              SynologyUploadService uploadService,
                              EhNetworkConfig networkConfig,
                              GallerySourceClient gallerySource,
                              ArchiveCoverFingerprintExtractor coverExtractor,
                              @Qualifier("backgroundTaskExecutor") TaskExecutor executor) {
        this.galleriesMapper = galleriesMapper;
        this.reviewMapper = reviewMapper;
        this.archiveReader = archiveReader;
        this.uploadService = uploadService;
        this.networkConfig = networkConfig;
        this.gallerySource = gallerySource;
        this.coverExtractor = coverExtractor;
        this.executor = executor;
    }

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
            List<String> archives = archiveReader.listArchives().stream()
                    .filter(ArchiveSyncService::isArchive)
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .toList();
            Set<String> exactArchiveNames = new HashSet<>(archives);

            QueryWrapper<EhGalleriesEntity> allGalleryQuery = new QueryWrapper<>();
            allGalleryQuery.isNotNull("filename").ne("filename", "").orderByAsc("gid");
            List<EhGalleriesEntity> allGalleries = galleriesMapper.selectList(allGalleryQuery);
            Set<Long> groupsAlreadyArchived = findArchivedGroups(allGalleries, archives);
            for (EhGalleriesEntity gallery : allGalleries) {
                if (gallery.getStoragePath() != null && !gallery.getStoragePath().isBlank()) {
                    groupsAlreadyArchived.add(canonicalGid(gallery));
                }
            }
            List<EhGalleriesEntity> galleries = allGalleries.stream()
                    .filter(gallery -> gallery.getDuplicateOfGid() == null)
                    .toList();
            total = galleries.size();

            reviewMapper.delete(new QueryWrapper<>());
            for (EhGalleriesEntity gallery : galleries) {
                String expected = gallery.getFilename();
                if (!exactArchiveNames.contains(expected) && !groupsAlreadyArchived.contains(gallery.getGid())) {
                    MatchResult match = findCandidates(gallery, archives);
                    ArchiveSyncReviewEntity review = new ArchiveSyncReviewEntity();
                    review.setGid(gallery.getGid());
                    review.setTitle(gallery.getTitle());
                    review.setExpectedFilename(expected);
                    review.setCandidateFilenames(match.filenames());
                    review.setSelectedFilename(match.filenames().size() == 1 ? match.filenames().get(0) : null);
                    review.setMatchType(match.type());
                    review.setStatus("PENDING");
                    review.setMessage(match.message());
                    reviewMapper.insert(review);
                }
                scanned.incrementAndGet();
            }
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
            executor.execute(() -> repairArchive(gid, actualFilename));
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

    /** 为已选归档补齐内容说明和规范名称，成功发布后更新画廊与审核记录。 */
    private void repairArchive(Long gid, String actualFilename) {
        Path local = null;
        try {
            EhGalleriesEntity gallery = galleriesMapper.selectById(gid);
            ArchiveSyncReviewEntity review = requireReview(gid);
            if (gallery == null) throw new IllegalStateException("画廊记录不存在");
            String targetFilename = review.getExpectedFilename();
            local = createTempArchive(gid);
            Path target = local;
            archiveReader.read(actualFilename, input -> {
                Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
                return null;
            });

            boolean injected = false;
            if (!hasComicInfo(local)) {
                ComicInfoInjector.inject(local, buildComicInfo(gallery));
                injected = true;
            }

            if (injected) {
                uploadService.upload(local, targetFilename);
                if (!actualFilename.equalsIgnoreCase(targetFilename)) archiveReader.delete(actualFilename);
            } else if (!actualFilename.equals(targetFilename)) {
                renameToDatabaseFilename(gid, actualFilename, targetFilename);
            }

            ArchiveSyncReviewEntity update = new ArchiveSyncReviewEntity();
            update.setGid(gid);
            update.setSelectedFilename(targetFilename);
            update.setStatus("COMPLETED");
            update.setMessage(injected ? "已补写 ComicInfo.xml 并按数据库文件名发布" : "已按数据库文件名完成同步");
            reviewMapper.updateById(update);
        } catch (Exception failure) {
            ArchiveSyncReviewEntity update = new ArchiveSyncReviewEntity();
            update.setGid(gid);
            update.setStatus("FAILED");
            update.setMessage(truncate(rootMessage(failure)));
            reviewMapper.updateById(update);
        } finally {
            activeRepairs.remove(gid);
            if (local != null) {
                try {
                    Files.deleteIfExists(local);
                    Files.deleteIfExists(local.resolveSibling(local.getFileName() + ".inject.tmp"));
                } catch (IOException ignored) {
                // 临时文件清理失败不影响已完成的修复，后续维护时仍可清理残留。
                }
            }
        }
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
                    matchCovers(gid, session);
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

    /** 比较源封面与候选归档封面，只在分数和领先差距都足够时给出明确推荐。 */
    private void matchCovers(Long gid, SynologyArchiveReader.ArchiveSession session) throws Exception {
        ArchiveSyncReviewEntity review = requireReview(gid);
        EhGalleriesEntity gallery = galleriesMapper.selectById(gid);
        if (gallery == null) throw new IllegalStateException("画廊记录不存在");
        GalleryPageFingerprint source = gallerySource.fetchCover(gid, gallery.getToken(), gallery.getGalleryUrl());
        if (source == null) throw new IOException("EH 页面没有可计算的源封面");
        Map<String, Integer> scores = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        for (String filename : review.getCandidateFilenames()) {
            try {
                GalleryPageFingerprint candidate = session.read(filename,
                        input -> coverExtractor.extract(input, gid, filename));
                scores.put(filename, coverSimilarity(source, candidate));
            } catch (Exception failure) {
                failures.add(filename + ": " + rootMessage(failure));
            }
        }
        if (scores.isEmpty()) {
            throw new IOException(failures.isEmpty() ? "所有候选均没有可用封面" : failures.get(0));
        }
        List<String> ranked = scores.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                        .thenComparing(Map.Entry::getKey, String.CASE_INSENSITIVE_ORDER))
                .map(Map.Entry::getKey).toList();
        Map<String, Integer> rankedScores = new LinkedHashMap<>();
        ranked.forEach(filename -> rankedScores.put(filename, scores.get(filename)));
        int top = rankedScores.get(ranked.get(0));
        int second = ranked.size() > 1 ? rankedScores.get(ranked.get(1)) : 0;
        boolean confident = top >= COVER_MATCH_THRESHOLD && (ranked.size() == 1 || top - second >= COVER_MATCH_MARGIN);

        ArchiveSyncReviewEntity update = new ArchiveSyncReviewEntity();
        update.setGid(gid);
        update.setCandidateFilenames(ranked);
        update.setCoverScores(rankedScores);
        update.setCoverStatus(confident ? "MATCHED" : "AMBIGUOUS");
        update.setCoverCheckedAt(new Date());
        if (confident) {
            update.setSelectedFilename(ranked.get(0));
            update.setCoverMessage("封面最高相似度 " + top + "%（领先 " + (top - second) + " 分），已预选首位候选");
            coverMatched.incrementAndGet();
        } else {
            update.setCoverMessage("封面最高相似度 " + top + "%"
                    + (ranked.size() > 1 ? "（与次位相差 " + (top - second) + " 分）" : "") + "，请人工确认");
        }
        if (!failures.isEmpty()) {
            update.setCoverMessage(truncate(update.getCoverMessage() + "；另有 " + failures.size() + " 个候选读取失败"));
        }
        reviewMapper.updateById(update);
    }

    static int coverSimilarity(GalleryPageFingerprint source, GalleryPageFingerprint candidate) {
        if (source == null || candidate == null) return 0;
        int distance = Math.min(
                PerceptualHash.distance(source.getPerceptualHash(), candidate.getPerceptualHash()),
                PerceptualHash.distance(source.getCenterHash(), candidate.getCenterHash()));
        return Math.max(0, Math.min(100, (int) Math.round((64 - distance) * 100D / 64D)));
    }

    static MatchResult findCandidates(EhGalleriesEntity gallery, List<String> archives) {
        if (gallery == null || gallery.getGid() == null || archives == null) {
            return new MatchResult("MISSING", List.of(), "未找到候选文件");
        }
        String gidPrefix = "[" + gallery.getGid() + "]";
        List<String> gidMatches = archives.stream()
                .filter(name -> name.regionMatches(true, 0, gidPrefix, 0, gidPrefix.length()))
                .filter(name -> name.length() == gidPrefix.length()
                        || Character.isWhitespace(name.charAt(gidPrefix.length())))
                .toList();
        if (!gidMatches.isEmpty()) {
            return new MatchResult("GID", gidMatches,
                    gidMatches.size() == 1 ? "按 GID 找到唯一旧文件" : "按 GID 找到多个候选文件，需人工确认");
        }

        List<String> titles = new ArrayList<>();
        addNormalized(titles, gallery.getTitle());
        addNormalized(titles, gallery.getOriginalTitle());
        List<String> fragments = new ArrayList<>();
        addFragments(fragments, gallery.getTitle());
        addFragments(fragments, gallery.getOriginalTitle());
        List<String> titleMatches = archives.stream()
                .filter(name -> {
                    String normalized = normalizeArchiveName(name);
                    return titles.stream().anyMatch(title -> title.length() >= 6
                            && (normalized.contains(title) || title.contains(normalized)));
                }).toList();
        if (!titleMatches.isEmpty()) {
            return new MatchResult("TITLE", titleMatches,
                    titleMatches.size() == 1 ? "按完整画廊名称找到唯一旧文件" : "按完整画廊名称找到多个候选文件，需人工确认");
        }

        List<ScoredFilename> scored = new ArrayList<>();
        for (String archive : archives) {
            String normalized = normalizeArchiveName(archive);
            double score = titles.stream().mapToDouble(title -> diceSimilarity(title, normalized)).max().orElse(0);
            double fragmentScore = fragments.stream().filter(normalized::contains)
                    .mapToDouble(fragment -> Math.min(0.78, 0.42 + fragment.length() / 80D))
                    .max().orElse(0);
            score = Math.max(score, fragmentScore);
            if (score >= 0.35) scored.add(new ScoredFilename(archive, score));
        }
        scored.sort(Comparator.comparingDouble(ScoredFilename::score).reversed()
                .thenComparing(ScoredFilename::filename, String.CASE_INSENSITIVE_ORDER));
        if (!scored.isEmpty()) {
            double floor = Math.max(0.35, scored.get(0).score() - 0.12);
            List<String> fuzzy = scored.stream().filter(item -> item.score() >= floor)
                    .limit(MAX_FUZZY_CANDIDATES).map(ScoredFilename::filename).toList();
            return new MatchResult("FUZZY", fuzzy,
                    fuzzy.size() == 1 ? "按标题片段模糊匹配到唯一候选" : "按标题片段找到多个候选文件，需人工确认");
        }
        return new MatchResult("MISSING", List.of(), "GID、完整标题和标题片段均未匹配到文件");
    }

    private static void addNormalized(List<String> values, String value) {
        String normalized = normalize(value);
        if (normalized.length() >= 4 && !values.contains(normalized)) values.add(normalized);
    }

    private static void addFragments(List<String> values, String value) {
        if (value == null) return;
        String normalizedValue = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        for (String part : normalizedValue.split("[\\p{P}\\p{S}\\s]+")) {
            String fragment = normalize(part);
            if (fragment.length() >= 6 && !FRAGMENT_STOP_WORDS.contains(fragment)
                    && !values.contains(fragment)) values.add(fragment);
        }
    }

    private static String normalizeArchiveName(String filename) {
        String withoutExtension = EXTENSION.matcher(filename == null ? "" : filename).replaceFirst("");
        return normalize(LEADING_GID.matcher(withoutExtension).replaceFirst(""));
    }

    private static String normalize(String value) {
        if (value == null) return "";
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{P}\\p{S}\\s]+", "");
    }

    private static double diceSimilarity(String left, String right) {
        if (left.isEmpty() || right.isEmpty()) return 0;
        if (left.equals(right)) return 1;
        if (left.length() < 2 || right.length() < 2) return left.equals(right) ? 1 : 0;
        Map<String, Integer> leftPairs = bigrams(left);
        Map<String, Integer> rightPairs = bigrams(right);
        int overlap = 0;
        for (Map.Entry<String, Integer> entry : leftPairs.entrySet()) {
            overlap += Math.min(entry.getValue(), rightPairs.getOrDefault(entry.getKey(), 0));
        }
        return 2D * overlap / ((left.length() - 1) + (right.length() - 1));
    }

    private static Map<String, Integer> bigrams(String value) {
        Map<String, Integer> result = new HashMap<>();
        for (int i = 0; i < value.length() - 1; i++) result.merge(value.substring(i, i + 2), 1, Integer::sum);
        return result;
    }

    private Path createTempArchive(Long gid) throws IOException {
        String configured = networkConfig.getDownload() == null ? null : networkConfig.getDownload().getTempDir();
        Path directory = configured == null || configured.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir")) : Path.of(configured);
        Files.createDirectories(directory);
        return Files.createTempFile(directory, "archive-sync-" + gid + "-", ".cbz");
    }

    private void renameToDatabaseFilename(Long gid, String source, String target) throws Exception {
        if (!source.equalsIgnoreCase(target)) {
            archiveReader.rename(source, target);
            return;
        }
        // SMB 共享可能不区分大小写，仅改变大小写时先用中间名，避免被当作目标已存在。
        String temporary = ".archive-sync-" + gid + "-" + UUID.randomUUID() + ".cbz";
        archiveReader.rename(source, temporary);
        try {
            archiveReader.rename(temporary, target);
        } catch (Exception failure) {
            try {
                archiveReader.rename(temporary, source);
            } catch (Exception rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
    }

    private static boolean hasComicInfo(Path archive) throws IOException {
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            return zip.stream().map(ZipEntry::getName)
                    .anyMatch(ComicInfoInjector.COMIC_INFO_ENTRY::equalsIgnoreCase);
        }
    }

    private static ComicInfo buildComicInfo(EhGalleriesEntity gallery) {
        List<String> writers = new ArrayList<>();
        List<String> tags = new ArrayList<>();
        if (gallery.getTags() != null) {
            for (String tag : gallery.getTags()) {
                if (tag != null && (tag.startsWith("artist:") || tag.startsWith("group:"))) {
                    writers.add(tag.substring(tag.indexOf(':') + 1));
                } else if (tag != null) {
                    tags.add(tag);
                }
            }
        }
        return ComicInfo.builder().title(gallery.getTitle()).series(Constants.KOMGA_TARGET_SERIES)
                .summary(gallery.getSummary()).writers(writers).tags(tags).build();
    }

    private static boolean isArchive(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".cbz") || lower.endsWith(".zip");
    }

    private static Long canonicalGid(EhGalleriesEntity gallery) {
        return gallery.getDuplicateOfGid() == null ? gallery.getGid() : gallery.getDuplicateOfGid();
    }

    static Set<Long> findArchivedGroups(List<EhGalleriesEntity> galleries, List<String> archives) {
        if (galleries == null || archives == null) return Set.of();
        Set<Long> archiveGids = new HashSet<>();
        Set<String> archiveNames = new HashSet<>();
        Set<String> archiveBases = new HashSet<>();
        for (String archive : archives) {
            if (archive == null) continue;
            archiveNames.add(archive.toLowerCase(Locale.ROOT));
            archiveBases.add(EXTENSION.matcher(archive).replaceFirst("").toLowerCase(Locale.ROOT));
            var matcher = LEADING_GID.matcher(archive);
            if (matcher.find()) {
                try {
                    archiveGids.add(Long.parseLong(matcher.group(1)));
                } catch (NumberFormatException ignored) {
            // 超出整数范围的文件名前缀不能作为数据库中的 GID。
                }
            }
        }
        Set<Long> result = new HashSet<>();
        for (EhGalleriesEntity gallery : galleries) {
            String filename = gallery.getFilename();
            String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
            String base = EXTENSION.matcher(lower).replaceFirst("");
            if (archiveGids.contains(gallery.getGid()) || archiveNames.contains(lower) || archiveBases.contains(base)) {
                result.add(canonicalGid(gallery));
            }
        }
        return result;
    }

    private static String rootMessage(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null && current.getCause() != current) current = current.getCause();
        String message = current.getMessage();
        return current.getClass().getSimpleName() + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private static String truncate(String value) {
        return value == null ? "unknown" : value.substring(0, Math.min(950, value.length()));
    }

    /**
     * 归档文件名匹配结果。
     *
     * @param type      匹配类型
     * @param filenames 候选归档文件名
     * @param message   附加提示信息
     */
    record MatchResult(String type, List<String> filenames, String message) {
    }

    /**
     * 带相似度分值的归档文件名候选。
     *
     * @param filename 归档文件名
     * @param score    相似度分值，越高越接近
     */
    private record ScoredFilename(String filename, double score) {
    }
}
