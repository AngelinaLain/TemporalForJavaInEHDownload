package com.checker.service;

import com.checker.manager.account.PixivTokenCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Map;

/** Persisted HTTP proxy settings shared by Pixiv, its worker, and EH gallery requests. */
@Service
public class PixivProxySettingsService {
    public static final String KEY = "pixiv:proxy:settings:v1";

    private final StringRedisTemplate redis;
    private final PixivTokenCipher cipher;
    private final String fallbackUrl;
    private final String fallbackUsername;
    private final String fallbackPassword;

    public PixivProxySettingsService(StringRedisTemplate redis, PixivTokenCipher cipher,
                                     @Value("${pixiv.cover-proxy:}") String fallbackUrl,
                                     @Value("${pixiv.cover-proxy-username:}") String fallbackUsername,
                                     @Value("${pixiv.cover-proxy-password:}") String fallbackPassword) {
        this.redis = redis;
        this.cipher = cipher;
        String url = fallbackUrl == null ? "" : fallbackUrl.trim();
        String username = fallbackUsername == null ? "" : fallbackUsername;
        String password = fallbackPassword == null ? "" : fallbackPassword;
        if (!url.isEmpty()) {
            URI parsed = URI.create(url);
            if (parsed.getRawUserInfo() != null) {
                String[] credentials = parsed.getUserInfo().split(":", 2);
                if (username.isEmpty()) username = credentials[0];
                if (password.isEmpty() && credentials.length > 1) password = credentials[1];
                try {
                    url = new URI(parsed.getScheme(), null, parsed.getHost(), parsed.getPort(),
                            parsed.getPath(), parsed.getQuery(), parsed.getFragment()).toString();
                } catch (URISyntaxException invalid) {
                    throw new IllegalArgumentException("Pixiv HTTP 代理地址非法", invalid);
                }
            }
        }
        this.fallbackUrl = url;
        this.fallbackUsername = username;
        this.fallbackPassword = password;
    }

    public ProxySettings current() {
        Map<Object, Object> stored = redis.opsForHash().entries(KEY);
        if (stored.isEmpty()) return new ProxySettings(fallbackUrl == null ? "" : fallbackUrl,
                fallbackUsername == null ? "" : fallbackUsername,
                fallbackPassword == null ? "" : fallbackPassword);
        String encrypted = value(stored, "password_ciphertext");
        return new ProxySettings(value(stored, "url"), value(stored, "username"),
                encrypted.isEmpty() ? "" : cipher.decrypt(encrypted));
    }

    public ProxyView get() {
        ProxySettings settings = current();
        return new ProxyView(settings.url(), settings.username(), !settings.password().isEmpty(),
                Boolean.TRUE.equals(redis.hasKey(KEY)) ? "SAVED" : "ENVIRONMENT");
    }

    public synchronized ProxyView update(ProxyUpdate request) {
        if (request == null) throw new IllegalArgumentException("缺少 Pixiv 代理设置");
        String url = validateUrl(request.url());
        String username = request.username() == null ? "" : request.username().trim();
        if (username.length() > 256 || username.contains("\n") || username.contains("\r"))
            throw new IllegalArgumentException("代理用户名非法");
        if (request.clearPassword() && request.password() != null && !request.password().isEmpty())
            throw new IllegalArgumentException("不能同时设置和清除代理密码");
        String password = request.clearPassword() ? "" :
                request.password() == null || request.password().isEmpty() ? current().password() : request.password();
        if (password.length() > 1024) throw new IllegalArgumentException("代理密码过长");
        if (username.isEmpty() && !password.isEmpty()) throw new IllegalArgumentException("代理密码需要用户名");
        redis.opsForHash().putAll(KEY, Map.of("url", url, "username", username,
                "password_ciphertext", password.isEmpty() ? "" : cipher.encrypt(password)));
        return new ProxyView(url, username, !password.isEmpty(), "SAVED");
    }

    private static String value(Map<Object, Object> values, String key) {
        Object value = values.get(key);
        return value == null ? "" : value.toString();
    }

    public static String validateUrl(String address) {
        if (address == null || address.isBlank()) throw new IllegalArgumentException("请输入 Pixiv HTTP 代理地址");
        String trimmed = address.trim();
        if (trimmed.length() > 2048) throw new IllegalArgumentException("Pixiv 代理地址过长");
        try {
            URI uri = URI.create(trimmed);
            if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                    uri.getPort() < 1 || uri.getPort() > 65535 || uri.getRawUserInfo() != null ||
                    (uri.getRawPath() != null && !uri.getRawPath().isEmpty() && !"/".equals(uri.getRawPath())) ||
                    uri.getRawQuery() != null || uri.getRawFragment() != null)
                throw new IllegalArgumentException("代理地址须为不含账号密码的 HTTP URL，如 http://10.10.10.32:7893");
            return trimmed;
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("代理地址须为不含账号密码的 HTTP URL，如 http://10.10.10.32:7893");
        }
    }

    public record ProxySettings(String url, String username, String password) { }
    public record ProxyView(String url, String username, boolean passwordConfigured, String source) { }
    public record ProxyUpdate(String url, String username, String password, boolean clearPassword) { }
}
