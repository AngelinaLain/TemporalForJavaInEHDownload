package com.checker.infrastructure.network;

import com.checker.config.EhNetworkConfig;
import com.checker.shared.ErrorType;
import io.temporal.failure.ApplicationFailure;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;

/**
 * 封装源站请求和大文件下载，统一处理 Cookie、代理切换、限流及网络重试。
 * 下载使用磁盘分片和校验信息续传，普通网页请求与长时间文件下载分别控制超时。
 */
@Slf4j
@Component
public class EhNetworkClient {

    @Autowired
    private EhNetworkConfig netConfig;

    private final EhRequestPool pool = new EhRequestPool();
    /** 代理或账号切换的最大尝试次数。 */
    private static final int MAX_FAILOVER_ATTEMPTS = 6;
    /**
     * 读取代理与账号池并创建客户端，配置全局限流器，供之后的请求共享。
     */
    @PostConstruct
    public void init() {
        pool.init(netConfig);
    }

    /** 按管理页设置热更新代理和请求频率。 */
    public synchronized void applyRuntimeSettings(List<EhNetworkConfig.Proxy> proxies, EhNetworkConfig.RateLimit rateConfig) {
        pool.applyRuntimeSettings(proxies, rateConfig);
    }

    /** 热更新账号池。 */
    public void applyCookieAccounts(List<EhNetworkConfig.Cookies> accounts) {
        pool.applyCookieAccounts(accounts);
    }

    /** 使用独立会话登录并验证账号。 */
    public EhNetworkConfig.Cookies login(String username, String password) throws IOException {
        return EhForumLogin.login(pool, username, password);
    }

    /**
     * 通过统一限流和故障切换逻辑读取网页内容。
     *
     * @return 页面 HTML 文本
     */
    public String getHtml(String url) {
        log.info("正在请求 EHentai 页面: {}", url);
        return executeWithFailover(url, requestBuilder -> requestBuilder.get().build());
    }

    /**
     * 按大小上限读取二进制响应，超出限制或源站返回错误时终止，避免无限占用内存。
     *
     * @return 二进制响应内容
     * @throws IllegalArgumentException 大小上限不在 1-100MB 范围内时抛出
     * @throws ApplicationFailure 图片资源下载失败时抛出
     */
    public byte[] getBytes(String url, long maxBytes) {
        if (maxBytes <= 0 || maxBytes > 100L * 1024 * 1024) {
            throw new IllegalArgumentException("二进制响应大小上限必须在 1-100MB 之间");
        }
        Exception lastFailure = null;
        for (int attempt = 0; attempt < MAX_FAILOVER_ATTEMPTS; attempt++) {
            var entry = pool.pickAvailableClient();
            Request.Builder builder = pool.buildBaseRequest(url);
            String cookie = pool.pickCookie();
            if (cookie != null) builder.header("Cookie", cookie);
            pool.acquireRateLimitPermit(url);
            try (Response response = entry.client.newCall(builder.get().build()).execute()) {
                int status = response.code();
                if (status == 403 || status == 502) {
                    pool.coolDown(entry);
                    lastFailure = new IOException("图片节点返回 HTTP " + status);
                    continue;
                }
                if (!response.isSuccessful() || response.body() == null) {
                    throw new IOException("图片请求失败: HTTP " + status);
                }
                long declared = response.body().contentLength();
                if (declared > maxBytes) throw new IOException("图片响应超过大小限制: " + declared);
                try (java.io.InputStream input = response.body().byteStream();
                     java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
                    byte[] buffer = new byte[32 * 1024];
                    long total = 0;
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        total += read;
                        if (total > maxBytes) throw new IOException("图片响应超过大小限制: " + total);
                        output.write(buffer, 0, read);
                    }
                    return output.toByteArray();
                }
            } catch (Exception e) {
                lastFailure = e;
                log.warn("二进制资源请求失败 (第 {} 次): {} - URL: {}", attempt + 1, e.getMessage(), url);
            }
        }
        throw ApplicationFailure.newFailure("图片资源下载失败: "
                        + (lastFailure == null ? "unknown" : lastFailure.getMessage()),
                ErrorType.NETWORK_ERROR.getCode());
    }

    /**
     * 发送表单请求，并复用账号、代理与错误处理规则。
     *
     * @return 响应正文文本
     */
    public String postForm(String url, Map<String, Object> formParams) {
        log.info("正在提交 EHentai 表单: {}", url);
        FormBody.Builder formBuilder = new FormBody.Builder();
        if (formParams != null) {
            formParams.forEach((k, v) -> formBuilder.add(k, String.valueOf(v)));
        }
        return executeWithFailover(url, requestBuilder -> requestBuilder.post(formBuilder.build()).build());
    }

    /**
     * 发送 JSON 请求，供源站元数据等接口使用。
     *
     * @return 响应正文文本
     */
    public String postJson(String url, String jsonBody) {
        log.info("正在提交 JSON 请求: {}", url);
        RequestBody body = RequestBody.create(jsonBody, MediaType.parse("application/json; charset=utf-8"));
        return executeWithFailover(url, requestBuilder -> requestBuilder.post(body).build());
    }

    /**
     * 轮流选择可用代理和账号；节点被阻止时冷却，账号失效时切换，配额等明确错误直接交给工作流。
     */
    private String executeWithFailover(String url, RequestFactory requestFactory) {
        Exception lastFailure = null;
        for (int attempt = 0; attempt < MAX_FAILOVER_ATTEMPTS; attempt++) {
            var entry = pool.pickAvailableClient();
            String cookie = pool.pickCookie();

            Request.Builder builder = pool.buildBaseRequest(url);
            if (cookie != null) {
                builder.header("Cookie", cookie);
            }
            Request request = requestFactory.build(builder);

            pool.acquireRateLimitPermit(url);

            try (Response response = entry.client.newCall(request).execute()) {
                int status = response.code();
                if (status == 403 || status == 502) {
                    long cooldownMs = pool.coolDown(entry);
                    log.warn("⛔ 代理遭遇 403/502，已冷却 {} 秒并切换下一个代理 (第 {} 次尝试) - URL: {}",
                            cooldownMs / 1000, attempt + 1, url);
                    lastFailure = ApplicationFailure.newFailure("IP 被封禁或节点不可用", ErrorType.IP_BANNED.getCode());
                    continue;
                }
                return handleResponse(url, response);
            } catch (ApplicationFailure failure) {
                if (ErrorType.COOKIE_EXPIRED.getCode().equals(failure.getType())) {
                    log.warn("🔄 Cookie 已失效，切换到下一个账号重试 (第 {} 次尝试) - URL: {}", attempt + 1, url);
                    lastFailure = failure;
                    continue;
                }
                throw failure;
            } catch (Exception e) {
                log.warn("网络请求异常 (第 {} 次尝试): {} - URL: {}", attempt + 1, e.getMessage(), url);
                lastFailure = e;
            }
        }
        if (lastFailure instanceof ApplicationFailure failure) {
            throw failure;
        }
        log.error("网络请求发生未知致命异常: {}", lastFailure != null ? lastFailure.getMessage() : "unknown");
        throw ApplicationFailure.newFailure("代理失效或网络无法连接: " + (lastFailure != null ? lastFailure.getMessage() : "unknown"),
                ErrorType.NETWORK_ERROR.getCode());
    }

    /**
     * 检查响应状态及登录页特征，把配额不足、凭据失效和普通网络故障区分开。
     */
    private String handleResponse(String url, Response response) throws IOException {
        int status = response.code();
        if (status == 509) {
            log.error("配额超限 (509 Bandwidth Exceeded) - URL: {}", url);
            throw ApplicationFailure.newFailure("触发 509 配额超限", ErrorType.QUOTA_EXCEEDED.getCode());
        }
        if (!response.isSuccessful()) {
            log.error("请求失败，HTTP 状态码: {} - URL: {}", status, url);
            throw new RuntimeException("请求异常: HTTP " + status);
        }
        ResponseBody body = response.body();
        String bodyStr = body != null ? body.string() : "";
        // Cookie 失效检测：响应内容含有登录表单特征，说明被重定向到登录页
        if (bodyStr.contains("ipb_login_form") || bodyStr.contains("Please login to continue")) {
            log.error("❌ Cookie 已失效，被重定向至登录页 - URL: {}", url);
            throw ApplicationFailure.newNonRetryableFailure(
                    "Cookie 已失效，需要人工更新", ErrorType.COOKIE_EXPIRED.getCode());
        }
        return bodyStr;
    }

    /**
     * 把下载内容流式写入磁盘分片，依据已保存的响应校验信息请求剩余字节，并报告进度。
     * 源站不支持断点、响应范围不一致或文件已变化时重新开始，避免把不同内容拼成一个归档。
     * 只有实际字节数符合预期才发布为完成文件；普通网络故障保留断点重试，真正取消立即退出。
     *
     * @return 下载完成后的文件总字节数
     */
    public long downloadWithResume(String url, Path target) throws IOException {
        return downloadWithResume(url, target, bytes -> {
        });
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
        return new EhResumableDownload(pool, netConfig).downloadWithResume(url, target, progress);
    }

    /**
     * 构造 HTTP 请求的函数式接口，用于在不同请求形态之间复用统一的客户端配置。
     */
    @FunctionalInterface
    private interface RequestFactory {
        /**
         * 基于给定的请求构造器生成请求。
         *
         * @param builder 请求构造器
         * @return 构造完成的请求
         */
        Request build(Request.Builder builder);
    }

}
