package com.checker.manager.archive;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.Credentials;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.time.Duration;

/** Cover traffic alone uses the OpenWrt proxy; Temporal gRPC remains direct. */
@Component
public class PixivCoverClient {
    private final OkHttpClient client;
    private final boolean proxyConfigured;

    public PixivCoverClient(@Value("${pixiv.cover-proxy:}") String proxyAddress,
                            @Value("${pixiv.cover-proxy-username:}") String proxyUser,
                            @Value("${pixiv.cover-proxy-password:}") String proxyPassword) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(45));
        proxyConfigured = proxyAddress != null && !proxyAddress.isBlank();
        if (proxyConfigured) {
            URI proxy = URI.create(proxyAddress);
            if (!"http".equalsIgnoreCase(proxy.getScheme()) || proxy.getHost() == null || proxy.getPort() < 1)
                throw new IllegalArgumentException("PIXIV_PROXY must be an HTTP proxy URL");
            builder.proxy(new Proxy(Proxy.Type.HTTP, new InetSocketAddress(proxy.getHost(), proxy.getPort())));
            if (proxyUser != null && !proxyUser.isBlank()) {
                builder.proxyAuthenticator((route, response) -> {
                    if (response.request().header("Proxy-Authorization") != null) return null;
                    return response.request().newBuilder().header("Proxy-Authorization",
                            Credentials.basic(proxyUser, proxyPassword == null ? "" : proxyPassword)).build();
                });
            }
        }
        client = builder.build();
    }

    public Cover download(String url) throws IOException {
        if (url == null || url.isBlank()) return new Cover(null, null);
        if (!proxyConfigured) throw new IOException("PIXIV_PROXY is required for cover download");
        URI uri = URI.create(url);
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null ||
                !(host.equals("pximg.net") || host.endsWith(".pximg.net"))) {
            throw new IOException("Unsupported Pixiv cover host");
        }
        Request request = new Request.Builder().url(url).header("Referer", "https://pixiv.net").get().build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("Cover download HTTP " + response.code());
            String type = response.header("Content-Type", "").split(";", 2)[0].trim().toLowerCase();
            if (!"image/jpeg".equals(type) && !"image/png".equals(type)) throw new IOException("Unsupported cover type");
            byte[] bytes = response.body().byteStream().readNBytes(10 * 1024 * 1024 + 1);
            if (bytes.length > 10 * 1024 * 1024) throw new IOException("Cover exceeds 10 MiB");
            return new Cover(bytes, type);
        }
    }
    public record Cover(byte[] bytes, String type) { }
}
