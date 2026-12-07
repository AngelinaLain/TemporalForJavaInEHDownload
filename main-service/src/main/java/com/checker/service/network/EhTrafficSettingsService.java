package com.checker.service.network;

import com.checker.config.EhNetworkConfig;
import com.checker.infrastructure.network.EhNetworkClient;
import com.checker.manager.ai.AiProviderSecretCipher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Keeps EH's live client in sync with the shared Pixiv proxy and saved EH rate limits. */
@Slf4j
@Service
public class EhTrafficSettingsService {
    private static final String RATE_KEY = "eh:traffic:settings:v1";
    private static final String PROXY_KEY = "pixiv:proxy:settings:v1";

    private final StringRedisTemplate redis;
    private final AiProviderSecretCipher cipher;
    private final EhNetworkConfig config;
    private final EhNetworkClient client;
    private final String fallbackPixivUrl;
    private final String fallbackPixivUsername;
    private final String fallbackPixivPassword;
    private NetworkSnapshot applied;
    private boolean readFailure;

    public EhTrafficSettingsService(StringRedisTemplate redis, AiProviderSecretCipher cipher,
                                    EhNetworkConfig config, EhNetworkClient client,
                                    @Value("${PIXIV_PROXY:}") String fallbackPixivUrl,
                                    @Value("${PIXIV_PROXY_USERNAME:}") String fallbackPixivUsername,
                                    @Value("${PIXIV_PROXY_PASSWORD:}") String fallbackPixivPassword,
                                    @Value("${PROXY_USERNAME:}") String legacyUsername,
                                    @Value("${PROXY_PASSWORD:}") String legacyPassword) {
        this.redis = redis;
        this.cipher = cipher;
        this.config = config;
        this.client = client;
        this.fallbackPixivUrl = fallbackPixivUrl;
        this.fallbackPixivUsername = fallbackPixivUsername == null || fallbackPixivUsername.isBlank()
                ? legacyUsername : fallbackPixivUsername;
        this.fallbackPixivPassword = fallbackPixivPassword == null || fallbackPixivPassword.isBlank()
                ? legacyPassword : fallbackPixivPassword;
    }

    public RateSettings get() {
        Map<Object, Object> values = redis.opsForHash().entries(RATE_KEY);
        EhNetworkConfig.RateLimit defaults = config.getRateLimit();
        return new RateSettings(
                booleanValue(values.get("enabled"), defaults.isEnabled()),
                number(values.get("limit_for_period"), defaults.getLimitForPeriod(), 1, 6000),
                number(values.get("refresh_period_seconds"), defaults.getLimitRefreshPeriodSeconds(), 1, 3600),
                number(values.get("timeout_seconds"), defaults.getTimeoutDurationSeconds(), 1, 3600),
                number(values.get("proxy_cooldown_seconds"), defaults.getProxyCooldownSeconds(), 0, 3600));
    }

    public synchronized RateSettings update(RateSettings settings) {
        if (settings == null) throw new IllegalArgumentException("缺少 EH 流量设置");
        redis.opsForHash().putAll(RATE_KEY, Map.of(
                "enabled", settings.enabled().toString(),
                "limit_for_period", settings.limitForPeriod().toString(),
                "refresh_period_seconds", settings.refreshPeriodSeconds().toString(),
                "timeout_seconds", settings.timeoutSeconds().toString(),
                "proxy_cooldown_seconds", settings.proxyCooldownSeconds().toString()));
        applyLatest();
        return get();
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 1000)
    public synchronized void refresh() {
        try {
            applyLatest();
            readFailure = false;
        } catch (RuntimeException failure) {
            if (!readFailure) log.warn("EH 网络配置暂时无法刷新，沿用现有设置：{}", failure.getClass().getSimpleName());
            readFailure = true;
        }
    }

    private void applyLatest() {
        NetworkSnapshot current = new NetworkSnapshot(proxySettings(), get());
        if (!current.equals(applied)) {
            client.applyRuntimeSettings(current.proxies(), current.rate().toConfig());
            applied = current;
        }
    }

    private List<EhNetworkConfig.Proxy> proxySettings() {
        Map<Object, Object> values = redis.opsForHash().entries(PROXY_KEY);
        if (!values.isEmpty()) {
            String encrypted = string(values.get("password_ciphertext"));
            return List.of(proxy(string(values.get("url")), string(values.get("username")),
                    encrypted.isEmpty() ? "" : cipher.decrypt(encrypted)));
        }
        if (fallbackPixivUrl != null && !fallbackPixivUrl.isBlank()) {
            URI uri = URI.create(fallbackPixivUrl);
            String username = fallbackPixivUsername == null ? "" : fallbackPixivUsername;
            String password = fallbackPixivPassword == null ? "" : fallbackPixivPassword;
            if (uri.getUserInfo() != null) {
                String[] parts = uri.getUserInfo().split(":", 2);
                if (username.isBlank()) username = parts[0];
                if (password.isBlank() && parts.length > 1) password = parts[1];
            }
            return List.of(proxy(fallbackPixivUrl, username, password));
        }
        List<EhNetworkConfig.Proxy> pool = config.getProxyPool();
        if (pool != null && !pool.isEmpty()) {
            List<EhNetworkConfig.Proxy> valid = new ArrayList<>();
            pool.stream().filter(EhNetworkConfig.Proxy::isConfigured).forEach(valid::add);
            if (!valid.isEmpty()) return List.copyOf(valid);
        }
        return config.getProxy() != null && config.getProxy().isConfigured()
                ? List.of(config.getProxy()) : List.of();
    }

    private static EhNetworkConfig.Proxy proxy(String address, String username, String password) {
        URI uri = URI.create(address);
        if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                uri.getPort() < 1 || uri.getPort() > 65535) throw new IllegalArgumentException("共享代理地址无效");
        EhNetworkConfig.Proxy value = new EhNetworkConfig.Proxy();
        value.setType("http");
        value.setHost(uri.getHost());
        value.setPort(uri.getPort());
        value.setUsername(username);
        value.setPassword(password);
        return value;
    }

    private static String string(Object value) { return value == null ? "" : value.toString(); }

    private static int number(Object value, long fallback, int minimum, int maximum) {
        if (value == null) return (int) fallback;
        try {
            int parsed = Integer.parseInt(value.toString());
            return parsed >= minimum && parsed <= maximum ? parsed : (int) fallback;
        } catch (NumberFormatException invalid) { return (int) fallback; }
    }

    private static boolean booleanValue(Object value, boolean fallback) {
        if (value == null) return fallback;
        String text = value.toString();
        return "true".equalsIgnoreCase(text) ? true : "false".equalsIgnoreCase(text) ? false : fallback;
    }

    private record NetworkSnapshot(List<EhNetworkConfig.Proxy> proxies, RateSettings rate) { }

    public record RateSettings(Boolean enabled, Integer limitForPeriod, Integer refreshPeriodSeconds,
                               Integer timeoutSeconds, Integer proxyCooldownSeconds) {
        public RateSettings {
            if (enabled == null || limitForPeriod == null || limitForPeriod < 1 || limitForPeriod > 6000 ||
                    refreshPeriodSeconds == null || refreshPeriodSeconds < 1 || refreshPeriodSeconds > 3600 ||
                    timeoutSeconds == null || timeoutSeconds < 1 || timeoutSeconds > 3600 ||
                    proxyCooldownSeconds == null || proxyCooldownSeconds < 0 || proxyCooldownSeconds > 3600)
                throw new IllegalArgumentException("EH 流量设置超出允许范围");
        }

        private EhNetworkConfig.RateLimit toConfig() {
            EhNetworkConfig.RateLimit value = new EhNetworkConfig.RateLimit();
            value.setEnabled(enabled);
            value.setLimitForPeriod(limitForPeriod);
            value.setLimitRefreshPeriodSeconds(refreshPeriodSeconds);
            value.setTimeoutDurationSeconds(timeoutSeconds);
            value.setProxyCooldownSeconds(proxyCooldownSeconds);
            return value;
        }
    }
}
