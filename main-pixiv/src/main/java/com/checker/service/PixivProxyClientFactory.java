package com.checker.service;

import okhttp3.Credentials;
import okhttp3.OkHttpClient;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Builds Pixiv HTTP clients from the latest saved proxy settings. */
@Component
public class PixivProxyClientFactory {
    private final PixivProxySettingsService settings;
    private PixivProxySettingsService.ProxySettings activeSettings;
    private final Map<Duration, OkHttpClient> clients = new HashMap<>();

    public PixivProxyClientFactory(PixivProxySettingsService settings) {
        this.settings = settings;
    }

    public synchronized OkHttpClient create(Duration timeout) {
        PixivProxySettingsService.ProxySettings current = settings.current();
        if (current.url() == null || current.url().isBlank())
            throw new IllegalStateException("请先在 Pixiv 流量与代理设置中配置 HTTP 代理");
        if (!current.equals(activeSettings)) {
            clients.clear();
            activeSettings = current;
        }
        return clients.computeIfAbsent(timeout, ignored -> build(current, timeout));
    }

    private OkHttpClient build(PixivProxySettingsService.ProxySettings current, Duration timeout) {
        URI uri = URI.create(PixivProxySettingsService.validateUrl(current.url()));
        OkHttpClient.Builder builder = new OkHttpClient.Builder().callTimeout(timeout)
                .proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(uri.getHost(), uri.getPort())));
        if (current.username() != null && !current.username().isBlank()) {
            builder.proxyAuthenticator((route, response) -> {
                if (response.request().header("Proxy-Authorization") != null) return null;
                return response.request().newBuilder().header("Proxy-Authorization",
                        Credentials.basic(current.username(), current.password())).build();
            });
        }
        return builder.build();
    }
}
