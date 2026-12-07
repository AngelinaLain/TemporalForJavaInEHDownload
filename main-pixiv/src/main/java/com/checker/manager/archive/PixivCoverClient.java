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

/**
 * Pixiv 封面与正文内嵌图片下载客户端。
 *
 * <p>图片流量统一走 OpenWrt 代理，且只允许 pximg.net 域名下的 HTTPS 地址。</p>
 */
@Component
public class PixivCoverClient {
    /** 下载图片用的 HTTP 客户端。 */
    private final OkHttpClient client;
    /** 是否已配置代理。 */
    private final boolean proxyConfigured;

    /**
     * 构造下载客户端，并按需装配 HTTP 代理。
     *
     * @param proxyAddress  HTTP 代理地址，为空表示不启用代理
     * @param proxyUser     代理用户名，可为空
     * @param proxyPassword 代理密码，可为空
     * @throws IllegalArgumentException 代理地址不是合法的 HTTP 代理 URL 时抛出
     */
    public PixivCoverClient(@Value("${pixiv.cover-proxy:}") String proxyAddress,
                            @Value("${pixiv.cover-proxy-username:}") String proxyUser,
                            @Value("${pixiv.cover-proxy-password:}") String proxyPassword) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(45));
        proxyConfigured = proxyAddress != null && !proxyAddress.isBlank();
        if (proxyConfigured) {
            URI proxy = URI.create(proxyAddress);
            if (!"http".equalsIgnoreCase(proxy.getScheme()) || proxy.getHost() == null || proxy.getPort() < 1)
                throw new IllegalArgumentException("PIXIV_PROXY 必须是 HTTP 代理 URL");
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

    /**
     * 下载封面图。
     *
     * @param url 图片地址
     * @return 图片字节与 MIME 类型；地址为空时两者均为 {@code null}
     * @throws IOException 未配置代理、地址非法或下载失败时抛出
     */
    public Cover download(String url) throws IOException {
        return fetch(url, false);
    }

    /**
     * 下载正文内嵌图片，额外允许 GIF 并放宽体积上限。
     *
     * @param url 图片地址
     * @return 图片字节与 MIME 类型；地址为空时两者均为 {@code null}
     * @throws IOException 未配置代理、地址非法或下载失败时抛出
     */
    public Cover downloadEmbedded(String url) throws IOException {
        return fetch(url, true);
    }

    /**
     * 校验地址与响应后读取图片字节。
     *
     * @param url      图片地址，可为空
     * @param embedded 是否为正文内嵌图片，决定是否允许 GIF 与 20MB 上限
     * @return 图片字节与 MIME 类型
     * @throws IOException 未配置代理、域名不受支持、HTTP 失败、类型不支持或超出体积上限时抛出
     */
    private Cover fetch(String url, boolean embedded) throws IOException {
        if (url == null || url.isBlank()) return new Cover(null, null);
        if (!proxyConfigured) throw new IOException("下载封面必须配置 PIXIV_PROXY");
        URI uri = URI.create(url);
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null ||
                !(host.equals("pximg.net") || host.endsWith(".pximg.net"))) {
            throw new IOException("不支持的 Pixiv 封面域名");
        }
        Request request = new Request.Builder().url(url).header("Referer", "https://pixiv.net").get().build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) throw new IOException("封面下载返回 HTTP " + response.code());
            String type = response.header("Content-Type", "").split(";", 2)[0].trim().toLowerCase();
            if (!"image/jpeg".equals(type) && !"image/png".equals(type) &&
                    !(embedded && "image/gif".equals(type))) throw new IOException("不支持的 Pixiv 图片类型");
            int limit = (embedded ? 20 : 10) * 1024 * 1024;
            byte[] bytes = response.body().byteStream().readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("Pixiv 图片超出大小限制");
            return new Cover(bytes, type);
        }
    }
    /**
     * 一张图片的字节内容与 MIME 类型。
     *
     * @param bytes 图片字节
     * @param type  MIME 类型
     */
    public record Cover(byte[] bytes, String type) { }
}
