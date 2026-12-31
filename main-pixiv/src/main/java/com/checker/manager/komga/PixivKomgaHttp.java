package com.checker.manager.komga;

import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;

/** 复用同一个连接池和鉴权配置，统一处理错误响应和物理路径。 */
final class PixivKomgaHttp {
    /** 调用 Komga 的 HTTP 客户端，单次调用超时 30 秒。 */
    final OkHttpClient http = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(30)).build();
    /** JSON 序列化器。 */
    final ObjectMapper mapper;
    /** Komga 服务地址，末尾斜杠已去掉。 */
    final String base;
    /** Komga X-API-Key。 */
    final String apiKey;

    PixivKomgaHttp(String url, String apiKey, ObjectMapper mapper) {
        this.base = url == null ? "" : url.replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.mapper = mapper;
    }

    static String physicalPath(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            String path = raw.startsWith("file:") ? URI.create(raw.replace(" ", "%20")).getPath() : raw;
            return path == null ? null : path.replace('\\', '/');
        } catch (IllegalArgumentException e) { return null; }
    }

    Request.Builder authorized(String url) {
        return new Request.Builder().url(url).header("X-API-Key", apiKey);
    }

    byte[] execute(Request request) throws IOException {
        try (Response response = http.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                String detail = response.body() == null ? "" : response.body().string();
                if (detail.length() > 300) detail = detail.substring(0, 300);
                throw new IOException("Komga " + request.method() + " " + request.url().encodedPath() +
                        " 返回 HTTP " + response.code() + (detail.isBlank() ? "" : "：" + detail));
            }
            return response.body() == null ? new byte[0] : response.body().bytes();
        }
    }
}
