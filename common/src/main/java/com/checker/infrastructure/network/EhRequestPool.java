package com.checker.infrastructure.network;

import cn.hutool.core.util.StrUtil;
import com.checker.config.EhNetworkConfig;
import com.checker.shared.ErrorType;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.temporal.failure.ApplicationFailure;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 网页、登录和归档下载共用同一组代理、账号轮转指针与限流器。 */
@Slf4j
final class EhRequestPool {
    /** 每个代理对应一个 OkHttpClient，未配置代理时退化为单一默认客户端 */
    private volatile List<ClientEntry> clientEntries = List.of();
    private final AtomicInteger proxyRoundRobin = new AtomicInteger(0);
    private final AtomicInteger cookieRoundRobin = new AtomicInteger(0);

    /** 全局令牌桶限流器，null 表示未启用 */
    private volatile RateLimiter rateLimiter;
    private volatile long proxyCooldownSeconds = 300;
    private List<EhNetworkConfig.Proxy> activeProxies = List.of();
    private EhNetworkConfig.RateLimit activeRateConfig;

    /** 参与轮转的 Cookie 账号集合 */
    private volatile List<EhNetworkConfig.Cookies> cookieAccounts = List.of();

    /** 单次请求的连接与读取超时时间（秒）。 */
    private static final int TIMEOUT_SECONDS = 15;
    void init(EhNetworkConfig netConfig) {
        // 1. 构建代理客户端池
        List<EhNetworkConfig.Proxy> proxies = buildProxyPool(netConfig);
        this.clientEntries = clientsFor(proxies);
        this.activeProxies = List.copyOf(proxies);
        if (proxies.isEmpty()) {
            log.info("未配置任何代理，使用默认直连客户端");
        } else {
            log.info("✅ 代理池初始化完成，共 {} 个代理", clientEntries.size());
        }

        // 2. 构建 Cookie 账号轮转池
        List<EhNetworkConfig.Cookies> accounts = new ArrayList<>();
        List<EhNetworkConfig.Cookies> pool = netConfig.getCookiePool();
        if (pool != null && !pool.isEmpty()) {
            pool.stream().filter(EhNetworkConfig.Cookies::isConfigured).forEach(accounts::add);
        }
        if (accounts.isEmpty() && netConfig.getCookies().isConfigured()) {
            accounts.add(netConfig.getCookies());
        }
        this.cookieAccounts = List.copyOf(accounts);
        if (cookieAccounts.isEmpty()) {
            log.warn("⚠️ 未配置 Cookie 账号，请求将不带 Cookie（可能无法抓取受限内容）");
        } else {
            log.info("✅ Cookie 账号池初始化完成，共 {} 个账号", cookieAccounts.size());
        }

        // 3. 初始化全局限流器（令牌桶）
        EhNetworkConfig.RateLimit rateConfig = netConfig.getRateLimit();
        activeRateConfig = rateConfig;
        proxyCooldownSeconds = rateConfig == null ? 300 : rateConfig.getProxyCooldownSeconds();
        if (rateConfig != null && rateConfig.isEnabled()) {
            RateLimiterConfig config = RateLimiterConfig.custom()
                    .limitForPeriod(rateConfig.getLimitForPeriod())
                    .limitRefreshPeriod(Duration.ofSeconds(rateConfig.getLimitRefreshPeriodSeconds()))
                    .timeoutDuration(Duration.ofSeconds(rateConfig.getTimeoutDurationSeconds()))
                    .build();
            this.rateLimiter = RateLimiter.of("eh-global", config);
            log.info("✅ EHentai 全局限流已启用: {} 请求 / {} 秒", rateConfig.getLimitForPeriod(),
                    rateConfig.getLimitRefreshPeriodSeconds());
        } else {
            log.warn("⚠️ EHentai 全局限流未启用，存在被封禁风险");
        }
    }

    /** 更新代理和限流器，已发出的请求继续使用原客户端。 */
    public synchronized void applyRuntimeSettings(List<EhNetworkConfig.Proxy> proxies, EhNetworkConfig.RateLimit rateConfig) {
        if (!proxies.equals(activeProxies)) {
            clientEntries = clientsFor(proxies);
            activeProxies = List.copyOf(proxies);
        }
        if (!rateConfig.equals(activeRateConfig)) {
            RateLimiter updatedLimiter = null;
            if (rateConfig.isEnabled()) {
                RateLimiterConfig config = RateLimiterConfig.custom()
                        .limitForPeriod(rateConfig.getLimitForPeriod())
                        .limitRefreshPeriod(Duration.ofSeconds(rateConfig.getLimitRefreshPeriodSeconds()))
                        .timeoutDuration(Duration.ofSeconds(rateConfig.getTimeoutDurationSeconds()))
                        .build();
                updatedLimiter = RateLimiter.of("eh-global", config);
            }
            rateLimiter = updatedLimiter;
            activeRateConfig = rateConfig;
        }
        proxyCooldownSeconds = rateConfig.getProxyCooldownSeconds();
        log.info("EH 网络设置已更新：{} 个代理，限流{}", proxies.size(), rateConfig.isEnabled() ? "开启" : "关闭");
    }

    /** 替换账号后从第一个账号重新轮转。 */
    public void applyCookieAccounts(List<EhNetworkConfig.Cookies> accounts) {
        cookieAccounts = List.copyOf(accounts);
        cookieRoundRobin.set(0);
    }

    private List<ClientEntry> clientsFor(List<EhNetworkConfig.Proxy> proxies) {
        List<ClientEntry> entries = new ArrayList<>();
        if (proxies != null) {
            for (EhNetworkConfig.Proxy proxyConfig : proxies) {
                entries.add(new ClientEntry(buildClient(proxyConfig), proxyConfig));
            }
        }
        if (entries.isEmpty()) entries.add(new ClientEntry(buildClient(null), null));
        return List.copyOf(entries);
    }

    /**
     * 整理可用代理配置，优先使用多代理池，没有时兼容单代理设置。
     */
    private List<EhNetworkConfig.Proxy> buildProxyPool(EhNetworkConfig netConfig) {
        List<EhNetworkConfig.Proxy> result = new ArrayList<>();
        List<EhNetworkConfig.Proxy> pool = netConfig.getProxyPool();
        if (pool != null && !pool.isEmpty()) {
            pool.stream().filter(EhNetworkConfig.Proxy::isConfigured).forEach(result::add);
        }
        if (result.isEmpty() && netConfig.getProxy() != null && netConfig.getProxy().isConfigured()) {
            result.add(netConfig.getProxy());
        }
        return result;
    }

    /**
     * 按代理地址和认证信息创建普通请求客户端，并设置连接与读取超时。
     */
    private OkHttpClient buildClient(EhNetworkConfig.Proxy proxyConfig) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        if (proxyConfig != null) {
            Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxyConfig.getHost(), proxyConfig.getPort()));
            builder.proxy(proxy);

            if (StrUtil.isNotBlank(proxyConfig.getUsername())) {
                builder.proxyAuthenticator((route, response) -> {
                    if (response.request().header("Proxy-Authorization") != null) return null;
                    String credential = Credentials.basic(proxyConfig.getUsername(),
                            proxyConfig.getPassword() == null ? "" : proxyConfig.getPassword());
                    return response.request().newBuilder()
                            .header("Proxy-Authorization", credential)
                            .build();
                });
                log.info("✅ OkHttp 代理认证已配置，安全隔离不污染全局: {}:{}", proxyConfig.getHost(), proxyConfig.getPort());
            }
        }
        return builder.build();
    }

    /**
     * 等待源站全局请求额度，超时后停止本次请求，避免突破配置的访问频率。
     */
    void acquireRateLimitPermit(String url) {
        RateLimiter limiter = this.rateLimiter;
        if (limiter == null) return;
        boolean permitted = limiter.acquirePermission();
        if (!permitted) {
            log.error("⏱️ 全局限流等待超时，请求被拒绝 - URL: {}", url);
            throw ApplicationFailure.newFailure("EHentai 全局限流等待超时", ErrorType.NETWORK_ERROR.getCode());
        }
    }

    /**
     * 从代理池轮换选择当前可用的客户端，全部处于冷却期时使用现有备用选择逻辑。
     */
    ClientEntry pickAvailableClient() {
        List<ClientEntry> entries = clientEntries;
        int size = entries.size();
        if (size == 1) return entries.get(0);

        long now = System.currentTimeMillis();
        int start = Math.floorMod(proxyRoundRobin.getAndIncrement(), size);
        ClientEntry fallback = entries.get(0);
        for (int i = 0; i < size; i++) {
            ClientEntry entry = entries.get((start + i) % size);
            if (entry.coolDownUntil <= now) {
                return entry;
            }
            fallback = entry;
        }
        log.warn("所有代理均处于冷却期，选用冷却剩余时间最短的代理");
        return fallback;
    }

    /**
     * 从有效账号池轮流取一个 Cookie，把请求分散到多个已配置账号。
     */
    String pickCookie() {
        List<EhNetworkConfig.Cookies> accounts = this.cookieAccounts;
        if (accounts.isEmpty()) return null;
        int index = Math.floorMod(cookieRoundRobin.getAndIncrement(), accounts.size());
        return accounts.get(index).getFullCookieString();
    }

    /** 单次下载固定账号列表及轮转起点，重试时不会被其他请求推进。 */
    DownloadAccounts downloadAccounts() {
        var accounts = cookieAccounts;
        int first = accounts.isEmpty() ? 0 : Math.floorMod(cookieRoundRobin.getAndIncrement(), accounts.size());
        return new DownloadAccounts(accounts, first);
    }

    record DownloadAccounts(List<EhNetworkConfig.Cookies> accounts, int first) {}

    long coolDown(ClientEntry entry) {
        long cooldownMs = TimeUnit.SECONDS.toMillis(proxyCooldownSeconds);
        entry.coolDownUntil = System.currentTimeMillis() + cooldownMs;
        return cooldownMs;
    }

    /**
     * 添加源站请求共用的浏览器标识等请求头，供不同请求类型复用。
     */
    Request.Builder buildBaseRequest(String url) {
        return new Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .header("Accept-Language", "en-US,en;q=0.9,zh-CN;q=0.8,zh;q=0.7");
    }

    /** 客户端条目：代理配置 + 冷却截止时间戳 */
    static final class ClientEntry {
        final OkHttpClient client;
        @SuppressWarnings("unused")
        final EhNetworkConfig.Proxy proxy;
        volatile long coolDownUntil = 0;

        ClientEntry(OkHttpClient client, EhNetworkConfig.Proxy proxy) {
            this.client = client;
            this.proxy = proxy;
        }
    }
}
