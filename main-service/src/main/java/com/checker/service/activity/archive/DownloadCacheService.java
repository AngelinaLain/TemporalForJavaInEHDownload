package com.checker.service.activity.archive;

import cn.hutool.core.util.StrUtil;
import com.checker.archive.ComicInfo;
import com.checker.archive.ComicInfoInjector;
import com.checker.config.EhNetworkConfig;
import com.checker.infrastructure.network.EhNetworkClient;
import com.checker.service.archive.ArchiveValidationService;
import io.temporal.activity.ActivityExecutionContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 管理本地归档缓存、续传、文件锁及元数据指纹。只在持有画廊锁时准备归档。 */
@Component
@Slf4j
@RequiredArgsConstructor
class DownloadCacheService {
    private static final long LOCK_WAIT_TIMEOUT_MS = 4 * 60_000;
    private final EhNetworkConfig netConfig;
    private final EhNetworkClient ehNetworkClient;

    void prepare(String downloadUrl, Long gid, Double sizeMb, ComicInfo comicInfo, Path zipFile,
                 Path cbzFile, Path metadataFingerprintFile, ActivityExecutionContext ctx,
                 ImportProgress progress) throws IOException {
        String metadataFingerprint = sha256(comicInfo.toXml());

        // 已完成的本地 CBZ 只有在 ZIP 深度校验通过后才允许直接重试上传。
        if (Files.isRegularFile(cbzFile)) {
            try {
                ArchiveValidationService.verifyImport(cbzFile, true, progress.heartbeatProgress("校验本地 CBZ", false));
            } catch (IOException invalidCbz) {
                log.warn("本地 CBZ 缓存无效，将重新下载, GID: {}, 原因: {}", gid, invalidCbz.getMessage());
                cleanupQuietly(cbzFile);
                Files.deleteIfExists(metadataFingerprintFile);
            }
        }

        if (!Files.isRegularFile(cbzFile)) {
            // 下载完成后、注入前崩溃时 archive.zip 会保留下来；校验通过即可继续后续阶段。
            if (Files.isRegularFile(zipFile)) {
                try {
                    ArchiveValidationService.verifyImport(zipFile, false, progress.heartbeatProgress("校验下载缓存", false));
                    log.info("⏭️ 检测到完整下载缓存，跳过网络下载, GID: {}", gid);
                } catch (IOException invalidZip) {
                    log.warn("下载缓存无效，清空后重新下载, GID: {}, 原因: {}", gid, invalidZip.getMessage());
                    cleanupDownloadCache(zipFile);
                }
            }

            if (!Files.isRegularFile(zipFile)) {
                ctx.heartbeat("开始本地下载, 预估 " + sizeMb + " MB: " + gid);
                long bytes = ehNetworkClient.downloadWithResume(downloadUrl, zipFile,
                        progress.heartbeatProgress("本地下载", true));
                progress.updateDownloadedBytesBestEffort(bytes);
                log.info("✅ 本地下载完成, GID: {}, 字节数: {}", gid, bytes);
                try {
                    ArchiveValidationService.verifyImport(zipFile, false, progress.heartbeatProgress("校验下载文件", false));
                } catch (IOException verifyEx) {
                    cleanupDownloadCache(zipFile);
                    throw new IOException("下载文件损坏（ZIP/CRC 校验失败）: " + verifyEx.getMessage(), verifyEx);
                }
            }

            ctx.heartbeat("注入 ComicInfo.xml: " + gid);
            ComicInfoInjector.inject(zipFile, comicInfo);
            moveAtomically(zipFile, cbzFile);
            Files.writeString(metadataFingerprintFile, metadataFingerprint, StandardCharsets.US_ASCII,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            ArchiveValidationService.verifyImport(cbzFile, true, progress.heartbeatProgress("校验注入结果", false));
        } else if (!metadataFingerprint.equals(readFingerprint(metadataFingerprintFile))) {
            // 元数据/简介在上次上传失败后发生变化时，只重新注入，不重复网络下载。
            ctx.heartbeat("刷新 ComicInfo.xml: " + gid);
            ComicInfoInjector.inject(cbzFile, comicInfo);
            Files.writeString(metadataFingerprintFile, metadataFingerprint, StandardCharsets.US_ASCII,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            ArchiveValidationService.verifyImport(cbzFile, true, progress.heartbeatProgress("校验元数据刷新结果", false));
        } else {
            log.info("⏭️ 检测到完整且元数据一致的 CBZ，直接重试上传, GID: {}", gid);
        }
    }

    /** 等待同一画廊的旧活动释放文件锁，期间持续心跳，并响应取消或中断。 */
    FileLock acquireWorkLock(FileChannel channel, ActivityExecutionContext ctx, Long gid) throws IOException {
        long deadline = System.currentTimeMillis() + LOCK_WAIT_TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) {
                    return lock;
                }
            } catch (OverlappingFileLockException ignored) {
                // 同 JVM 中另一个仍在退出的 Activity 持有锁，继续等待并发送心跳。
            }
            ctx.heartbeat("等待本地下载缓存锁: " + gid);
            try {
                Thread.sleep(1_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("等待本地下载缓存锁时被中断");
            }
        }
        throw new IOException("等待本地下载缓存锁超时: " + gid);
    }

    /** 计算阅读元数据指纹，判断缓存归档是否需要重新注入 ComicInfo。 */
    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }

    /** 读取上次注入的元数据指纹，缺失或不可读时让当前流程重新注入。 */
    private static String readFingerprint(Path file) {
        try {
            return Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.US_ASCII).trim() : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** 优先原子替换归档，文件系统不支持时退回普通替换。 */
    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 清除损坏原包及续传、注入辅助文件，避免下次复用坏缓存。 */
    private void cleanupDownloadCache(Path zipFile) throws IOException {
        Files.deleteIfExists(zipFile);
        Files.deleteIfExists(zipFile.resolveSibling(zipFile.getFileName() + ".part"));
        Files.deleteIfExists(zipFile.resolveSibling(zipFile.getFileName() + ".part.meta"));
        Files.deleteIfExists(zipFile.resolveSibling(zipFile.getFileName() + ".inject.tmp"));
    }

    /** 优先使用配置的持久缓存目录，无法创建时退回系统临时目录。 */
    Path resolveTempDir() {
        String dir = netConfig.getDownload() != null ? netConfig.getDownload().getTempDir() : null;
        Path path = StrUtil.isNotBlank(dir) ? Path.of(dir) : Path.of(System.getProperty("java.io.tmpdir"));
        try {
            Files.createDirectories(path);
        } catch (IOException e) {
            log.warn("创建临时目录失败，回退系统临时目录: {}", e.getMessage());
            path = Path.of(System.getProperty("java.io.tmpdir"));
        }
        return path;
    }

    /** 尽力清理单个临时文件，失败不覆盖主流程的成功或失败结果。 */
    private void cleanupQuietly(Path file) {
        try {
            if (file != null) {
                Files.deleteIfExists(file);
                Files.deleteIfExists(file.resolveSibling(file.getFileName() + ".part"));
            }
        } catch (IOException ignored) {
            // 忽略临时文件清理失败
        }
    }

    /** 发布和写库均成功后清理缓存、指纹和锁文件，再尝试移除空工作目录。 */
    void cleanupWorkDirectory(Path workDir, Path zipFile, Path cbzFile,
                                      Path metadataFingerprintFile, Path lockFile) {
        cleanupQuietly(zipFile);
        cleanupQuietly(cbzFile);
        cleanupQuietly(metadataFingerprintFile);
        cleanupQuietly(zipFile.resolveSibling(zipFile.getFileName() + ".part.meta"));
        cleanupQuietly(zipFile.resolveSibling(zipFile.getFileName() + ".inject.tmp"));
        cleanupQuietly(cbzFile.resolveSibling(cbzFile.getFileName() + ".inject.tmp"));
        cleanupQuietly(lockFile);
        try {
            Files.deleteIfExists(workDir);
        } catch (IOException e) {
            log.warn("本地工作目录清理失败，将由后续任务复用/清理: {}", workDir);
        }
    }
}
