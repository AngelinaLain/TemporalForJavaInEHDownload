package com.checker.service.archive;

import com.checker.archive.ComicInfoInjector;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.LongConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/** 保留导入与系列同步各自的格式范围和校验方式。 */
@Slf4j
public final class ArchiveValidationService {
    private static final long MAX_UNCOMPRESSED_ARCHIVE_BYTES = 20L * 1024 * 1024 * 1024;

    private ArchiveValidationService() {}

    /** 完整读取每个条目，触发 ZIP CRC 校验，并确认归档中至少包含一张图片。 */
    public static void verifyImport(Path archive, boolean requireComicInfo, LongConsumer progress) throws IOException {
        long archiveSize = Files.size(archive);
        if (archiveSize <= 0) {
            throw new IOException("归档文件为空");
        }
        // 先校验中央目录可读，再顺序读完所有条目以触发 CRC 检查。
        try (ZipFile ignored = new ZipFile(archive.toFile())) {
            // 打开 ZipFile 时会校验中央目录，先排除结构不完整的归档。
        }

        long ratioLimit = archiveSize > Long.MAX_VALUE / 200 ? Long.MAX_VALUE : archiveSize * 200;
        long expandedLimit = Math.min(MAX_UNCOMPRESSED_ARCHIVE_BYTES, Math.max(512L * 1024 * 1024, ratioLimit));
        // 同时限制解压总量和压缩倍率，避免校验消耗异常大的磁盘与处理时间。
        long expandedBytes = 0;
        int entries = 0;
        int images = 0;
        boolean comicInfoFound = false;
        byte[] buffer = new byte[128 * 1024];
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                entries++;
                String name = entry.getName();
                if (ComicInfoInjector.COMIC_INFO_ENTRY.equalsIgnoreCase(name)) {
                    comicInfoFound = true;
                }
                if (isImageEntry(name)) {
                    images++;
                }
                int read;
                while ((read = zis.read(buffer)) != -1) {
                    expandedBytes += read;
                    if (expandedBytes > expandedLimit) {
                        throw new IOException("归档解压后体积异常，疑似压缩炸弹");
                    }
                    progress.accept(expandedBytes);
                }
                zis.closeEntry();
            }
        }
        if (entries == 0 || images == 0) {
            throw new IOException("归档不包含有效图片条目");
        }
        if (requireComicInfo && !comicInfoFound) {
            throw new IOException("归档缺少 ComicInfo.xml");
        }
        log.info("📦 ZIP 深度校验通过，{} 个文件条目，{} 张图片，读取 {} 字节",
                entries, images, expandedBytes);
    }

    /** 根据文件扩展名统计归档图片条目，供完整性校验使用。 */
    private static boolean isImageEntry(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".avif")
                || lower.endsWith(".bmp") || lower.endsWith(".jfif") || lower.endsWith(".jxl")
                || lower.endsWith(".tif") || lower.endsWith(".tiff");
    }

    /** 检查归档是否可读且包含需要的内容，避免发布不完整的目标文件。 */
    public static void verifySeries(Path archive) throws IOException {
        try (org.apache.commons.compress.archivers.zip.ZipFile zip =
                     new org.apache.commons.compress.archivers.zip.ZipFile(archive.toFile())) {
            boolean image = false;
            var entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName().toLowerCase(Locale.ROOT);
                image |= name.matches(".*\\.(jpg|jpeg|png|gif|webp|bmp|avif|jxl)");
                try (var input = zip.getInputStream(entry)) {
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    byte[] buffer = new byte[64 * 1024];
                    long size = 0;
                    int n;
                    while ((n = input.read(buffer)) != -1) {
                        crc.update(buffer, 0, n);
                        size += n;
                    }
                    if (size != entry.getSize() || crc.getValue() != entry.getCrc()) {
                        throw new IOException("归档条目校验失败: " + entry.getName());
                    }
                }
            }
            if (!image) throw new IOException("归档内没有图片，拒绝同步");
        }
    }
}
