package com.checker.service.archive;

import com.checker.archive.ComicInfoInjector;
import com.checker.config.EhNetworkConfig;
import com.checker.dao.archive.ArchiveSyncReviewMapper;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.archive.SynologyArchiveReader;
import com.checker.manager.archive.SynologyUploadService;
import com.checker.model.dataobject.archive.ArchiveSyncReviewEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static com.checker.service.archive.ArchiveSyncErrors.*;

/** 修复归档的说明文件和名称，发布后记录结果并清理临时文件。 */
@Service
@RequiredArgsConstructor
class ArchiveRepairService {
    private final EhGalleriesMapper galleriesMapper;
    private final ArchiveSyncReviewMapper reviewMapper;
    private final SynologyArchiveReader archiveReader;
    private final SynologyUploadService uploadService;
    private final EhNetworkConfig networkConfig;
    private final ArchiveReviewService reviews;

    /** 为已选归档补齐内容说明和规范名称，成功发布后更新画廊与审核记录。 */
    void repairArchive(Long gid, String actualFilename, Runnable release) {
        Path local = null;
        try {
            EhGalleriesEntity gallery = galleriesMapper.selectById(gid);
            ArchiveSyncReviewEntity review = reviews.requireReview(gid);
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
                ComicInfoInjector.inject(local, ComicInfoFactory.forRepair(gallery));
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
            release.run();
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
}
