package com.checker.service.activity.archive;

import com.checker.archive.ComicInfo;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.archive.SynologyUploadService;
import com.checker.manager.collection.GallerySeriesPlacementService;
import com.checker.service.archive.ComicInfoFactory;
import com.checker.service.content.ComicQueue;
import com.checker.service.rss.RssCollectionService;
import com.checker.shared.ErrorType;
import io.temporal.activity.ActivityExecutionContext;
import io.temporal.client.ActivityCompletionException;
import io.temporal.failure.ApplicationFailure;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** 在同一把文件锁内准备缓存、更新视觉证据并上传，成功写库后才清理缓存。 */
@Component
@Slf4j
@RequiredArgsConstructor
class LocalImportService {
    private final EhGalleriesMapper galleriesMapper;
    private final SynologyUploadService uploadService;
    private final ComicQueue comicQueue;
    private final GallerySeriesPlacementService placementService;
    private final RssCollectionService rssCollections;
    private final ArchiveVisualIndexService visualIndex;
    private final DownloadCacheService cache;

    void run(String downloadUrl, Long gid, Double sizeMb, ActivityExecutionContext ctx) {
        ImportProgress progress = new ImportProgress(galleriesMapper, ctx, gid);
        ctx.heartbeat("加载画廊元数据: " + gid);

        EhGalleriesEntity gallery = galleriesMapper.selectById(gid);
        if (gallery == null) {
            throw ApplicationFailure.newFailure("画廊记录不存在: " + gid, ErrorType.SYNOLOGY_API_ERROR.getCode());
        }

        Path workDir = cache.resolveTempDir().resolve("gallery-" + gid);
        try {
            Files.createDirectories(workDir);
        } catch (IOException e) {
            throw ApplicationFailure.newFailure("创建本地下载工作目录失败: " + e.getMessage(),
                    ErrorType.SYNOLOGY_DOWNLOAD_ERROR.getCode());
        }

        Path zipFile = workDir.resolve("archive.zip");
        String targetFilename = buildTargetFilename(gid, gallery.getTitle());
        Path cbzFile = workDir.resolve("final.cbz");
        Path metadataFingerprintFile = workDir.resolve("comicinfo.sha256");
        Path lockFile = workDir.resolve(".lock");
        boolean succeeded = false;

        try (FileChannel lockChannel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = cache.acquireWorkLock(lockChannel, ctx, gid)) {
            // 同一 GID 的活动共用缓存目录，取得锁后才能续传、注入或清理，避免互相覆盖。
            rssCollections.assignForGallery(gid);
            GallerySeriesPlacementService.SeriesPlacement placement = placementService.resolve(gid);
            ComicInfo comicInfo = ComicInfoFactory.forImport(gallery, placement);
            cache.prepare(downloadUrl, gid, sizeMb, comicInfo, zipFile, cbzFile, metadataFingerprintFile, ctx, progress);
            visualIndex.refresh(cbzFile, gid, gallery, () -> ctx.heartbeat("生成 V3 视觉索引: " + gid));

            ctx.heartbeat("上传到群晖: " + targetFilename);
            try {
                uploadService.upload(cbzFile, placement.relativeDirectory(), targetFilename,
                        progress.heartbeatProgress("上传到群晖", false));
            } catch (ActivityCompletionException e) {
                throw e;
            } catch (ApplicationFailure e) {
                throw e;
            } catch (Exception e) {
                throw ApplicationFailure.newFailure("上传群晖失败: " + e.getMessage(),
                        ErrorType.SYNOLOGY_API_ERROR.getCode());
            }

            // 上传发布成功才保存实际位置；写库也成功后，最终清理阶段才删除可恢复缓存。
            EhGalleriesEntity update = new EhGalleriesEntity();
            update.setGid(gid);
            update.setFilename(targetFilename);
            update.setStoragePath(placement.relativeDirectory());
            update.setSeriesSyncSignature(placement.signature());
            galleriesMapper.updateById(update);

            comicQueue.onArchived(gid);
            succeeded = true;
            log.info("🎉 本地导入完成, GID: {}, 文件: {}", gid, targetFilename);
        } catch (ActivityCompletionException e) {
            throw e;
        } catch (ApplicationFailure e) {
            throw e;
        } catch (IOException e) {
            log.error("本地下载/注入失败, GID: {}", gid, e);
            throw ApplicationFailure.newFailure("本地下载/注入失败: " + e.getMessage(),
                    ErrorType.SYNOLOGY_DOWNLOAD_ERROR.getCode());
        } catch (Exception e) {
            log.error("本地导入失败, GID: {}", gid, e);
            throw ApplicationFailure.newFailure("本地导入失败: " + e.getMessage(),
                    ErrorType.SYNOLOGY_API_ERROR.getCode());
        } finally {
            if (succeeded) {
                cache.cleanupWorkDirectory(workDir, zipFile, cbzFile, metadataFingerprintFile, lockFile);
            }
        }
    }

    /**
     * 构建安全文件名：[gid] 清理后的标题.cbz，规避群晖「文件夹/文件名不合法或超长」问题。
     */
    private String buildTargetFilename(Long gid, String title) {
        String safeTitle = title == null ? "" : title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        safeTitle = safeTitle.replaceAll("[. ]+$", "");
        int fixedBytes = ("[" + gid + "] .cbz").getBytes(StandardCharsets.UTF_8).length;
        safeTitle = truncateUtf8(safeTitle, Math.max(32, 240 - fixedBytes));
        return "[" + gid + "] " + safeTitle + ".cbz";
    }

    /** 按完整字符限制 UTF-8 字节数，避免中文文件名被截成半个字符。 */
    private static String truncateUtf8(String value, int maxBytes) {
        StringBuilder result = new StringBuilder();
        int used = 0;
        for (int offset = 0; offset < value.length(); ) {
            int codePoint = value.codePointAt(offset);
            String next = new String(Character.toChars(codePoint));
            int bytes = next.getBytes(StandardCharsets.UTF_8).length;
            if (used + bytes > maxBytes) break;
            result.append(next);
            used += bytes;
            offset += Character.charCount(codePoint);
        }
        return result.toString();
    }
}
