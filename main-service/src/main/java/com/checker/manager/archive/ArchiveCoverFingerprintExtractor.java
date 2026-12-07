package com.checker.manager.archive;

import com.checker.dedupe.PerceptualHash;
import com.checker.dto.GalleryPageFingerprint;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** 顺序读取 CBZ/ZIP，找到第一张可以解码的图片后生成封面指纹，避免整本图片进入内存。 */
@Component
public class ArchiveCoverFingerprintExtractor {
    private static final int MAX_IMAGE_ATTEMPTS = 5;
    private static final int MAX_IMAGE_BYTES = 20 * 1024 * 1024;

    /**
     * 顺序查找第一张可解码图片并生成封面指纹，跳过目录和非图片条目。
     *
     * @param archive 归档输入流
     * @param gid 画廊 GID
     * @param filename 归档文件名
     * @return 封面指纹，无法识别时抛出异常
     * @throws IOException 读取归档失败或没有可识别图片时抛出
     */
    public GalleryPageFingerprint extract(InputStream archive, Long gid, String filename) throws IOException {
        int attempted = 0;
        Throwable firstFailure = null;
        try (ZipInputStream zip = new ZipInputStream(archive)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null && attempted < MAX_IMAGE_ATTEMPTS) {
                if (entry.isDirectory() || !isImage(entry.getName())) {
                    zip.closeEntry();
                    continue;
                }
                attempted++;
                try {
                    byte[] bytes = readBounded(zip, MAX_IMAGE_BYTES);
                    GalleryPageFingerprint result = PerceptualHash.fingerprint(
                            new ByteArrayInputStream(bytes), gid, 0, entry.getName(), "ARCHIVE_COVER");
                    if (result != null) return result;
                } catch (IOException | RuntimeException failure) {
                    if (firstFailure == null) firstFailure = failure;
                } finally {
                    zip.closeEntry();
                }
            }
        }
        String reason = firstFailure == null ? "压缩包前几项中没有可识别图片" : describe(firstFailure);
        throw new IOException("无法读取封面 " + filename + ": " + reason, firstFailure);
    }

    /** 在限制范围内读取图片，防止单个压缩条目占满内存。 */
    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(limit, 1024 * 1024));
        byte[] buffer = new byte[32 * 1024];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > limit) throw new IOException("封面图片超过 20MB 限制");
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static boolean isImage(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".bmp")
                || lower.endsWith(".jfif") || lower.endsWith(".tif") || lower.endsWith(".tiff");
    }

    private static String describe(Throwable failure) {
        String message = failure.getMessage();
        return failure.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }
}
