package com.checker.manager.dedupe;

import com.checker.dedupe.PerceptualHash;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.manager.archive.ArchiveSampleImageExtractor.SampleImage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** 从归档选取分散页面和封面，在专用线程池计算视觉指纹，并保留可用采样结果。 */
@Component
public class ArchiveVisualFingerprintExtractor {
    private static final Logger log = LoggerFactory.getLogger(ArchiveVisualFingerprintExtractor.class);
    private static final int SAMPLE_COUNT = 16;
    private final TaskExecutor fingerprintExecutor;

    /**
     * 注入视觉指纹计算所用的专用线程池。
     *
     * @param fingerprintExecutor 视觉指纹计算线程池
     */
    public ArchiveVisualFingerprintExtractor(
            @Qualifier("visualFingerprintExecutor") TaskExecutor fingerprintExecutor) {
        this.fingerprintExecutor = fingerprintExecutor;
    }

    /**
     * 边扫描归档边提交选中页的计算任务，最后汇总成功指纹并报告全部失败的情况。
     *
     * @param archive 归档输入流
     * @param gid 画廊 GID
     * @param expectedPages 归档的预期页数
     * @return 成功计算出的页面指纹列表
     * @throws IOException 所有采样页的视觉指纹均计算失败时抛出
     */
    public List<GalleryPageFingerprint> extract(InputStream archive, Long gid, Integer expectedPages) throws IOException {
        return scan(archive, gid, expectedPages, null);
    }

    public record Samples(List<GalleryPageFingerprint> pages, Map<Integer, SampleImage> images) {}

    /** 在同一次 ZIP 扫描中保留待推理的压缩图片，避免再次读 NAS。 */
    public Samples capture(InputStream archive, Long gid, Integer expectedPages) throws IOException {
        Map<Integer, SampleImage> images = new LinkedHashMap<>();
        var pages = scan(archive, gid, expectedPages, images);
        return new Samples(pages, images);
    }

    private List<GalleryPageFingerprint> scan(InputStream archive, Long gid, Integer expectedPages,
                                               Map<Integer, SampleImage> images) throws IOException {
        Set<Integer> selected = sampleIndexes(expectedPages, SAMPLE_COUNT);
        List<PendingFingerprint> pending = new ArrayList<>();
        int imageIndex = 0;
        try (ZipInputStream zip = new ZipInputStream(archive)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory() || !isImage(entry.getName())) {
                    zip.closeEntry();
                    continue;
                }
                // 最多额外保留一张命名封面，均匀抽取的尾页仍要参与比较。
                boolean regular = selected.isEmpty() ? imageIndex < SAMPLE_COUNT : selected.contains(imageIndex);
                boolean extraCover = isLikelyCover(entry.getName()) && !regular
                        && pending.stream().noneMatch(p -> isLikelyCover(p.pageName()));
                if (regular || extraCover) {
                    byte[] image = zip.readNBytes(20 * 1024 * 1024 + 1);
                    if (image.length > 20 * 1024 * 1024) {
                        log.warn("跳过超过 20 MiB 的抽样页, gid={}, page={}", gid, imageIndex);
                        zip.closeEntry();
                        imageIndex++;
                        continue;
                    }
                    int pageIndex = imageIndex;
                    String pageName = entry.getName();
                    if (images != null) images.put(pageIndex, new SampleImage(pageIndex, pageName, "application/octet-stream", image));
                    CompletableFuture<GalleryPageFingerprint> future = CompletableFuture.supplyAsync(() -> {
                        try {
                            return PerceptualHash.fingerprint(new ByteArrayInputStream(image),
                                    gid, pageIndex, pageName, "ARCHIVE");
                        } catch (IOException failure) {
                            throw new CompletionException(failure);
                        }
                    }, fingerprintExecutor);
                    pending.add(new PendingFingerprint(pageIndex, pageName, future));
                }
                zip.closeEntry();
                imageIndex++;
            }
        }
        List<GalleryPageFingerprint> result = new ArrayList<>(pending.size());
        Throwable firstFailure = null;
        for (PendingFingerprint item : pending) {
            try {
                GalleryPageFingerprint fingerprint = item.future().join();
                if (fingerprint != null) result.add(fingerprint);
            } catch (CompletionException failure) {
                Throwable cause = rootCause(failure);
                if (cause instanceof Error error) throw error;
                if (firstFailure == null) firstFailure = cause;
                log.warn("跳过无法生成视觉指纹的采样页, GID: {}, 页码: {}, 文件: {}, 原因: {}: {}",
                        gid, item.pageIndex(), item.pageName(), cause.getClass().getSimpleName(), cause.getMessage());
            }
        }
        if (result.isEmpty() && !pending.isEmpty() && firstFailure != null) {
            throw new IOException("所有采样页的视觉指纹均计算失败: " + describe(firstFailure), firstFailure);
        }
        return result;
    }

    /** 在已知页数范围内均匀选页，兼顾开头、结尾和中间内容。 */
    private Set<Integer> sampleIndexes(Integer pageCount, int limit) {
        if (pageCount == null || pageCount <= 0) return Set.of();
        int count = Math.min(pageCount, limit);
        LinkedHashSet<Integer> indexes = new LinkedHashSet<>();
        if (count == 1) {
            indexes.add(0);
            return indexes;
        }
        for (int i = 0; i < count; i++) {
            indexes.add((int) Math.round(i * (pageCount - 1D) / (count - 1D)));
        }
        return indexes;
    }

    private boolean isImage(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".bmp")
                || lower.endsWith(".jfif") || lower.endsWith(".tif") || lower.endsWith(".tiff");
    }

    /**
     * 按常见封面文件名补充采样，避免均匀抽样恰好漏掉封面。
     *
     * @return 文件名是否像封面图
     */
    public static boolean isLikelyCover(String name) {
        if (name == null) return false;
        String normalized = name.replace('\\', '/').toLowerCase(Locale.ROOT);
        int slash = normalized.lastIndexOf('/');
        String basename = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        int dot = basename.lastIndexOf('.');
        if (dot > 0) basename = basename.substring(0, dot);
        return basename.equals("cover") || basename.equals("front")
                || basename.startsWith("cover_") || basename.startsWith("cover-");
    }

    private static Throwable rootCause(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof CompletionException || current.getClass() == RuntimeException.class)
                && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    private static String describe(Throwable failure) {
        String message = failure.getMessage();
        return failure.getClass().getSimpleName()
                + (message == null || message.isBlank() ? "" : ": " + message);
    }

    private record PendingFingerprint(int pageIndex, String pageName,
                                      CompletableFuture<GalleryPageFingerprint> future) {
    }

}
