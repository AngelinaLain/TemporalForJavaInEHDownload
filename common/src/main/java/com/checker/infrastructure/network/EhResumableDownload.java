package com.checker.infrastructure.network;

import cn.hutool.core.util.StrUtil;
import com.checker.config.EhNetworkConfig;
import com.checker.shared.ErrorType;
import io.temporal.failure.ApplicationFailure;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;

/** 处理归档分片、响应范围校验、进度回调与网络重试。 */
@Slf4j
final class EhResumableDownload {
    /** 下载时的缓冲区大小（字节）。 */
    private static final int DOWNLOAD_BUFFER_BYTES = 128 * 1024;
    /** 下载进度回调的最小间隔（毫秒）。 */
    private static final long PROGRESS_CALLBACK_INTERVAL_MS = 1_000;

    private final EhRequestPool pool;
    private final EhNetworkConfig netConfig;

    EhResumableDownload(EhRequestPool pool, EhNetworkConfig netConfig) {
        this.pool = pool;
        this.netConfig = netConfig;
    }

    /**
     * 把下载内容流式写入磁盘分片，依据已保存的响应校验信息请求剩余字节，并报告进度。
     * 源站不支持断点、响应范围不一致或文件已变化时重新开始，避免把不同内容拼成一个归档。
     * 只有实际字节数符合预期才发布为完成文件；普通网络故障保留断点重试，真正取消立即退出。
     *
     * @return 下载完成后的文件总字节数
     * @throws IOException 网络中断、响应格式不符或写入分片失败时抛出
     * @throws ApplicationFailure 配额超限、Cookie 失效或下载直链过期时抛出
     */
    public long downloadWithResume(String url, Path target, LongConsumer progress) throws IOException {
        Path partFile = target.resolveSibling(target.getFileName() + ".part");
        Path metadataFile = partFile.resolveSibling(partFile.getFileName() + ".meta");
        ResumeMetadata metadata = loadResumeMetadata(metadataFile);
        IOException lastIoFailure = null;
        boolean sawBlockedProxy = false;
        int maxAttempts = Math.max(1, netConfig.getDownload().getMaxAttempts());
        // 每次下载独立遍历账号，避免并发请求推进全局轮询指针后反复命中失效账号。
        var rotation = pool.downloadAccounts();
        var accounts = rotation.accounts();
        int first = rotation.first();
        int expired = 0;

        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            long offset = Files.exists(partFile) ? Files.size(partFile) : 0;
            if (attempt == 0 && offset > 0) {
                log.info("🔄 检测到未完成下载片段 {} 字节，将从偏移处续传: {}", offset, url);
                progress.accept(offset);
            }

            var entry = pool.pickAvailableClient();
            Request.Builder builder = pool.buildBaseRequest(url)
                    .header("Range", "bytes=" + offset + "-")
                    .get();
            if (offset > 0 && metadata.validator() != null) {
                builder.header("If-Range", metadata.validator());
            }
            if (!accounts.isEmpty()) {
                var account = accounts.get((first + expired) % accounts.size());
                builder.header("Cookie", account.getFullCookieString());
            }

            pool.acquireRateLimitPermit(url);
            try (Response response = downloadClient(entry.client).newCall(builder.build()).execute()) {
                int status = response.code();
                if (status == 403 || status == 502) {
                    sawBlockedProxy = true;
                    pool.coolDown(entry);
                    lastIoFailure = new IOException("下载节点返回 HTTP " + status);
                    continue;
                }
                if (status == 509) {
                    throw ApplicationFailure.newNonRetryableFailure(
                            "触发 509 配额超限", ErrorType.QUOTA_EXCEEDED.getCode());
                }
                if (status == 429 || status == 503) {
                    long waitMs = backoffWaitMs(response, attempt);
                    log.warn("⏳ HTTP {} 下载限流，等待 {} 毫秒后重试 (第 {} 次尝试)",
                            status, waitMs, attempt + 1);
                    sleepInterruptibly(waitMs);
                    continue;
                }
                if (status == 416) {
                    long remoteTotal = parseUnsatisfiedRangeTotal(response.header("Content-Range"));
                    if (offset > 0 && remoteTotal == offset) {
                        return publishCompletedDownload(partFile, metadataFile, target, offset);
                    }
                    log.warn("Range 416 与本地缓存不匹配（本地 {}, 远端 {}），清空后重新下载", offset, remoteTotal);
                    resetPartialDownload(partFile, metadataFile);
                    metadata = ResumeMetadata.EMPTY;
                    lastIoFailure = new IOException("Range 416 与本地缓存不匹配");
                    continue;
                }

                ResponseBody body = response.body();
                if (body == null) {
                    throw new IOException("下载响应为空");
                }
                if (isHtmlResponse(response)) {
                    String html = body.string();
                    if (html.contains("ipb_login_form") || html.contains("Please login to continue")) {
                        if (++expired < accounts.size()) {
                            // 换号不消耗网络重试次数，下一次仍从当前分片位置继续。
                            attempt--;
                            continue;
                        }
                        throw ApplicationFailure.newNonRetryableFailure(
                                "没有可用的登录 Cookie，请更新账号", ErrorType.COOKIE_EXPIRED.getCode());
                    }
                    if (html.contains("509 Bandwidth Limit Exceeded") || html.contains("You have exceeded your image viewing limits")) {
                        throw ApplicationFailure.newNonRetryableFailure(
                                "触发 EHentai 下载配额限制", ErrorType.QUOTA_EXCEEDED.getCode());
                    }
                    // 临时归档直链通常在过期后返回一个 HTML 提示页。继续请求同一个 URL
                    // 不会恢复，立即交回 Workflow.retry 重新调用 extractDownloadUrl。
                    throw ApplicationFailure.newFailure(
                            "下载直链已失效，需要重新获取", ErrorType.DOWNLOAD_URL_EXPIRED.getCode());
                }

                long expectedTotal;
                boolean append;
                if (status == 206) {
                    ContentRange range = parseContentRange(response.header("Content-Range"));
                    if (range == null || range.start() != offset || range.end() < range.start()) {
                        throw new IOException("无效的 Content-Range: " + response.header("Content-Range")
                                + "，期望起点 " + offset);
                    }
                    if (offset > 0 && metadata.total() > 0 && metadata.total() != range.total()) {
                        log.warn("远端文件总长度已变化（{} -> {}），清空旧缓存后重新下载",
                                metadata.total(), range.total());
                        resetPartialDownload(partFile, metadataFile);
                        metadata = ResumeMetadata.EMPTY;
                        lastIoFailure = new IOException("远端文件总长度在续传期间发生变化");
                        continue;
                    }
                    String responseValidator = responseValidator(response);
                    if (offset > 0 && metadata.validator() != null && responseValidator != null
                            && !metadata.validator().equals(responseValidator)) {
                        log.warn("远端文件校验标识已变化，清空旧缓存后重新下载");
                        resetPartialDownload(partFile, metadataFile);
                        metadata = ResumeMetadata.EMPTY;
                        lastIoFailure = new IOException("远端文件在续传期间发生变化");
                        continue;
                    }
                    expectedTotal = range.total();
                    append = offset > 0;
                } else if (status == 200) {
                    // If-Range 不匹配或服务端不支持 Range 时会返回完整内容，必须覆盖旧缓存。
                    expectedTotal = body.contentLength();
                    append = false;
                    offset = 0;
                } else {
                    throw new IOException("下载失败，HTTP " + status);
                }

                metadata = new ResumeMetadata(response.header("ETag"), response.header("Last-Modified"), expectedTotal);
                saveResumeMetadata(metadataFile, metadata);
                long downloaded = streamResponseToFile(body, partFile, append, offset, expectedTotal, progress);
                if (expectedTotal > 0 && downloaded != expectedTotal) {
                    lastIoFailure = new IOException("下载长度不完整: " + downloaded + "/" + expectedTotal);
                    log.warn("{}，将从当前偏移继续", lastIoFailure.getMessage());
                    continue;
                }
                return publishCompletedDownload(partFile, metadataFile, target, downloaded);
            } catch (SocketTimeoutException e) {
                // SocketTimeoutException 继承 InterruptedIOException。旧逻辑把普通 TLS/读取超时
                // 误当作 Activity 取消并立即抛出，导致配置的多次断点重试从未执行。
                lastIoFailure = e;
                pool.coolDown(entry);
                log.warn("下载连接/读取超时 (第 {}/{} 次)，保留断点后重试: {}",
                        attempt + 1, maxAttempts, e.getMessage());
                waitBeforeDownloadRetry(attempt, maxAttempts);
            } catch (InterruptedIOException e) {
                if (Thread.currentThread().isInterrupted()) {
                    // 真正的线程中断/取消必须立即传播，让 Temporal 尽快停止 Activity。
                    throw e;
                }
                lastIoFailure = e;
                log.warn("下载 I/O 被中断 (第 {}/{} 次)，保留断点后重试: {}",
                        attempt + 1, maxAttempts, e.getMessage());
                waitBeforeDownloadRetry(attempt, maxAttempts);
            } catch (IOException e) {
                lastIoFailure = e;
                log.warn("流式下载异常 (第 {}/{} 次): {}", attempt + 1, maxAttempts, e.getMessage());
                waitBeforeDownloadRetry(attempt, maxAttempts);
            }
        }

        if (sawBlockedProxy && lastIoFailure != null) {
            throw ApplicationFailure.newFailure(
                    "IP 被封禁或下载节点不可用: " + lastIoFailure.getMessage(), ErrorType.IP_BANNED.getCode());
        }
        throw lastIoFailure != null ? lastIoFailure : new IOException("下载失败，已耗尽重试次数");
    }

    /**
     * 为长文件下载单独设置超时，避免普通网页请求的限制过早打断下载。
     */
    private OkHttpClient downloadClient(OkHttpClient baseClient) {
        EhNetworkConfig.Download config = netConfig.getDownload();
        return baseClient.newBuilder()
                .connectTimeout(Math.max(1, config.getConnectTimeoutSeconds()), TimeUnit.SECONDS)
                .readTimeout(Math.max(1, config.getReadTimeoutSeconds()), TimeUnit.SECONDS)
                .writeTimeout(Math.max(1, config.getWriteTimeoutSeconds()), TimeUnit.SECONDS)
                .build();
    }

    /**
     * 在仍有重试机会时按配置退避等待，并保持线程取消可以及时生效。
     */
    private void waitBeforeDownloadRetry(int attempt, int maxAttempts) throws InterruptedIOException {
        if (attempt + 1 >= maxAttempts) return;
        EhNetworkConfig.Download config = netConfig.getDownload();
        long initialMs = TimeUnit.SECONDS.toMillis(Math.max(1, config.getInitialBackoffSeconds()));
        long maxMs = TimeUnit.SECONDS.toMillis(Math.max(1, config.getMaxBackoffSeconds()));
        long multiplier = 1L << Math.min(attempt, 10);
        long waitMs = initialMs >= maxMs / multiplier ? maxMs : initialMs * multiplier;
        log.info("⏳ 下载网络恢复等待 {} 秒，之后从断点继续", TimeUnit.MILLISECONDS.toSeconds(waitMs));
        sleepInterruptibly(waitMs);
    }

    /**
     * 把响应分块写入分片文件，按续传偏移累计已下载字节并定期回报进度。
     */
    private long streamResponseToFile(ResponseBody body, Path partFile, boolean append, long initialOffset,
                                      long expectedTotal, LongConsumer progress) throws IOException {
        StandardOpenOption[] options = append
                ? new StandardOpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND}
                : new StandardOpenOption[]{StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING};
        long downloaded = initialOffset;
        long lastProgressAt = 0;
        byte[] buffer = new byte[DOWNLOAD_BUFFER_BYTES];
        try (InputStream in = body.byteStream(); OutputStream out = Files.newOutputStream(partFile, options)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
                downloaded += read;
                long now = System.currentTimeMillis();
                if (now - lastProgressAt >= PROGRESS_CALLBACK_INTERVAL_MS) {
                    progress.accept(downloaded);
                    lastProgressAt = now;
                }
                if (expectedTotal > 0 && downloaded > expectedTotal) {
                    throw new IOException("下载内容超过 Content-Range 声明长度");
                }
            }
        }
        progress.accept(downloaded);
        logDownloadProgress(downloaded, expectedTotal, partFile.getFileName());
        return downloaded;
    }

    private static void logDownloadProgress(long downloaded, long total, Path filename) {
        if (total > 0) {
            log.info("⏬ 下载进度: {}/{} 字节 ({}%) - {}", downloaded, total,
                    String.format("%.1f", downloaded * 100.0 / total), filename);
        } else {
            log.info("⏬ 下载完成: {} 字节 - {}", downloaded, filename);
        }
    }

    /**
     * 把完整分片替换为最终文件，再清理续传元数据，只在成功下载后发布文件。
     */
    private static long publishCompletedDownload(Path partFile, Path metadataFile, Path target, long totalBytes)
            throws IOException {
        try {
            Files.move(partFile, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(partFile, target, StandardCopyOption.REPLACE_EXISTING);
        }
        Files.deleteIfExists(metadataFile);
        log.info("✅ 流式下载完成，共 {} 字节: {}", totalBytes, target);
        return totalBytes;
    }

    /**
     * 解析源站返回的字节范围，供续传逻辑校验偏移和总长度。
     */
    private static ContentRange parseContentRange(String value) {
        if (value == null || !value.startsWith("bytes ")) return null;
        try {
            String[] sections = value.substring(6).split("/", 2);
            String[] bounds = sections[0].split("-", 2);
            if (sections.length != 2 || bounds.length != 2 || "*".equals(sections[1])) return null;
            return new ContentRange(Long.parseLong(bounds[0]), Long.parseLong(bounds[1]), Long.parseLong(sections[1]));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static long parseUnsatisfiedRangeTotal(String value) {
        if (value == null || !value.startsWith("bytes */")) return -1;
        try {
            return Long.parseLong(value.substring("bytes */".length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static boolean isHtmlResponse(Response response) {
        String contentType = response.header("Content-Type");
        return contentType != null && contentType.toLowerCase(java.util.Locale.ROOT).contains("text/html");
    }

    private static String responseValidator(Response response) {
        String etag = response.header("ETag");
        return StrUtil.isNotBlank(etag) ? etag : response.header("Last-Modified");
    }

    /**
     * 读取上次保存的响应校验信息，缺失或无法解析时按没有可用续传信息处理。
     */
    private static ResumeMetadata loadResumeMetadata(Path file) {
        if (!Files.isRegularFile(file)) return ResumeMetadata.EMPTY;
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
            long total = Long.parseLong(properties.getProperty("total", "-1"));
            return new ResumeMetadata(properties.getProperty("etag"), properties.getProperty("lastModified"), total);
        } catch (Exception e) {
            log.warn("断点元数据读取失败，将仅按本地长度尝试续传: {}", e.getMessage());
            return ResumeMetadata.EMPTY;
        }
    }

    /**
     * 保存本次响应的校验标记和总长度，供下载中断后验证分片是否仍可复用。
     */
    private static void saveResumeMetadata(Path file, ResumeMetadata metadata) throws IOException {
        Properties properties = new Properties();
        if (metadata.etag() != null) properties.setProperty("etag", metadata.etag());
        if (metadata.lastModified() != null) properties.setProperty("lastModified", metadata.lastModified());
        properties.setProperty("total", Long.toString(metadata.total()));
        try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            properties.store(writer, "resumable download metadata");
        }
    }

    /**
     * 清除不再可信的下载分片及其元数据，准备从头重新下载。
     */
    private static void resetPartialDownload(Path partFile, Path metadataFile) throws IOException {
        Files.deleteIfExists(partFile);
        Files.deleteIfExists(metadataFile);
    }

    /**
     * 描述服务端返回的字节区间，用于断点续传。
     *
     * @param start 区间起始字节（含）
     * @param end   区间结束字节（含）
     * @param total 文件总字节数
     */
    private record ContentRange(long start, long end, long total) {
    }

    /**
     * 记录用于断点续传的校验信息。
     *
     * @param etag         ETag 校验值，可空
     * @param lastModified 资源最后修改时间，可空
     * @param total        文件总字节数，未知时为 {@code -1}
     */
    private record ResumeMetadata(String etag, String lastModified, long total) {
        /** 空元数据，表示没有可用的续传校验信息。 */
        private static final ResumeMetadata EMPTY = new ResumeMetadata(null, null, -1);

        /**
         * 返回优先使用的校验值：ETag 优先，其次为最后修改时间。
         *
         * @return 校验值，两者都为空时返回 {@code null}
         */
        String validator() {
            return StrUtil.isNotBlank(etag) ? etag : (StrUtil.isNotBlank(lastModified) ? lastModified : null);
        }
    }

    /**
     * 429/503 退避等待：优先使用 Retry-After 头，否则按 2s × 2^n 指数退避，上限 60s。
     */
    private static long backoffWaitMs(Response response, int attempt) {
        String retryAfter = response.header("Retry-After");
        if (retryAfter != null) {
            try {
                long seconds = Long.parseLong(retryAfter.trim());
                return Math.min(Math.max(seconds, 1) * 1000, 60_000);
            } catch (NumberFormatException ignored) {
                // 非数字，走指数退避
            }
        }
        long base = 2000L << Math.min(attempt, 4);
        return Math.min(base, 60_000);
    }

    /**
     * 执行可被线程中断的等待，确保工作流取消不会被退避等待吞掉。
     */
    private static void sleepInterruptibly(long millis) throws InterruptedIOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("下载等待被中断");
        }
    }
}
