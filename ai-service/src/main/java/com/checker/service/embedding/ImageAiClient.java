package com.checker.service.embedding;

import com.checker.config.ImageAiProperties;
import com.checker.dto.VisualBatch;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Image AI v1.2。只允许访问配置的服务器，密钥和远端错误正文不转发给调用者。 */
@Service
public class ImageAiClient {
    private final ImageAiProperties config;
    private final RestTemplate http;
    private final RestTemplate contentHttp;
    private final Semaphore slot = new Semaphore(1, true);
    private final String base;

    public ImageAiClient(ImageAiProperties config) {
        this.config = config;
        this.base = config.getBaseUrl().strip().replaceAll("/+$", "") + "/v1/";
        var factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
                super.prepareConnection(connection, method);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(2500);
        factory.setReadTimeout(Math.max(2, Math.min(30, config.getTimeoutSeconds())) * 1000);
        this.http = new RestTemplate(factory);
        var slow = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String method) throws IOException {
                super.prepareConnection(connection, method);
                connection.setInstanceFollowRedirects(false);
            }
        };
        slow.setConnectTimeout(3000);
        slow.setReadTimeout(660_000);
        contentHttp = new RestTemplate(slow);
    }

    /** 正文只交给显式配置的内网 Image AI，不走通用供应商。 */
    public JsonNode comic(String route, Object body) {
        var uri = java.net.URI.create(base);
        try {
            var host = java.net.InetAddress.getByName(uri.getHost());
            if (!host.isSiteLocalAddress() && !host.isLoopbackAddress()) throw new IllegalStateException("仅允许内网节点");
        } catch (java.net.UnknownHostException e) {
            throw new IllegalStateException("内网节点不可达");
        }
        if (!java.util.Set.of("info", "ocr", "comic/layout", "vision/describe", "vision/page-role", "vision/scene", "vision/tracks", "content/summarize", "content/page-stream", "content/runtime", "content/runtime/apply", "content/compare", "content/models/upload", "content/evaluate", "content/verify-claims", "embedding/semantic").contains(route))
            throw new IllegalArgumentException("未知正文任务");
        var request = new HttpEntity<>(body, headers());
        for (int attempt=0; ; attempt++) {
            try {
                return contentHttp.exchange(base + route, body == null ? HttpMethod.GET : HttpMethod.POST,
                        request, JsonNode.class).getBody();
            } catch (RestClientResponseException ex) {
                if (ex.getStatusCode().value()!=429 || attempt>=2) throw ex;
                String delay = ex.getResponseHeaders()==null ? null : ex.getResponseHeaders().getFirst("Retry-After");
                int seconds = delay!=null && delay.matches("[0-9]{1,2}") ? Integer.parseInt(delay) : 2;
                try { Thread.sleep(Math.min(10, Math.max(1, seconds))*1000L); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("正文任务中断");
                }
            }
        }
    }

    private HttpHeaders headers() {
        if (!config.isEnabled() || config.getApiKey().isBlank() || config.getBaseUrl().isBlank()) {
            throw new IllegalStateException("Image AI 未配置");
        }
        var headers = new HttpHeaders();
        headers.set("X-API-Key", config.getApiKey());
        return headers;
    }

    /** 保留旧版 status 中的本地字段，避免旧客户端把远端版本写入本地缓存。 */
    public Map<String, Object> status() {
        var status = new LinkedHashMap<String, Object>();
        status.put("remoteEnabled", config.isEnabled());
        if (!config.isEnabled()) return status;
        try {
            JsonNode info = http.exchange(base + "info", HttpMethod.GET, new HttpEntity<>(headers()), JsonNode.class).getBody();
            if (info == null || !info.path("ready").asBoolean()
                    || !List.of("cuda", "rocm", "mps").contains(info.path("device").asText())) {
                status.put("remoteError", "GPU 未就绪");
                return status;
            }
            status.put("gpuName", info.path("gpu_name").asText(""));
            for (JsonNode entry : info.path("models")) {
                String name = entry.path("name").asText();
                String version = entry.path("version").asText("");
                if (!version.matches("[a-zA-Z0-9_.:-]{1,76}") || !entry.path("normalized").asBoolean(true)) continue;
                int dim = entry.path("dimension").asInt();
                if ("dinov2".equals(name) && dim == 384) status.put("dinoVersion", version);
                if ("clip".equals(name) && config.isClipEnabled() && dim == 512 && entry.path("supports_text").asBoolean()) {
                    status.put("clipVersion", version);
                }
            }
            if (!status.containsKey("dinoVersion")) status.put("remoteError", "未找到兼容的 DINOv2 模型");
            status.put("clipEnabled", config.isClipEnabled());
        } catch (RestClientResponseException error) {
            status.put("remoteError", "Image AI HTTP " + error.getStatusCode().value());
        } catch (RuntimeException error) {
            status.put("remoteError", "Image AI 未配置或连接失败");
        }
        return status;
    }

    public VisualBatch images(String model, String version, List<MultipartFile> images) throws IOException {
        if (!(model.equals("dinov2") || (model.equals("clip") && config.isClipEnabled()))
                || images.isEmpty() || images.size() > 16) throw new IllegalArgumentException("模型或批量大小无效");
        var parts = new LinkedMultiValueMap<String, Object>();
        for (var image : images) {
            if (image.isEmpty() || image.getSize() > 1024 * 1024) throw new IllegalArgumentException("缩略图大小无效");
            parts.add("images", new ByteArrayResource(image.getBytes()) {
                @Override public String getFilename() { return "page.png"; }
            });
        }
        var headers = headers();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        // 一页失败也必须回退整对，不能把缺页当成不匹配或混用两个向量空间。
        return request("embedding/batch?model=" + model, new HttpEntity<>(parts, headers),
                version, model.equals("dinov2") ? 384 : 512, images.size());
    }

    public VisualBatch texts(String version, List<String> prompts) {
        if (!config.isClipEnabled() || prompts.isEmpty() || prompts.size() > 100) {
            throw new IllegalArgumentException("文本批次无效");
        }
        return request("embedding/text", new HttpEntity<>(Map.of("texts", prompts), headers()),
                version, 512, prompts.size());
    }

    private VisualBatch request(String path, HttpEntity<?> entity, String version, int dimension, int size) {
        Response response = serialized(() -> http.postForObject(base + path, entity, Response.class));
        if (response == null || Boolean.FALSE.equals(response.normalized()) || response.count() != size) {
            throw new IllegalStateException("Image AI 批量响应异常");
        }
        var batch = new VisualBatch(response.model(), response.version(), response.dimension(), response.embeddings());
        batch.validate(version, dimension, size);
        return batch;
    }

    private <T> T serialized(Supplier<T> action) {
        try {
            if (!slot.tryAcquire(5, TimeUnit.SECONDS)) throw new IllegalStateException("GPU 忙");
            try {
                try {
                    return action.get();
                } catch (RestClientResponseException failure) {
                    if (failure.getStatusCode().value() != 429) throw failure;
                    var headers = failure.getResponseHeaders();
                    String delay = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
                    if (delay != null && !delay.matches("[0-5]")) throw failure;
                    TimeUnit.SECONDS.sleep(delay == null ? 2 : Integer.parseInt(delay));
                    return action.get();
                }
            } finally {
                slot.release();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待 GPU 时任务被中断");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Response(String model, @JsonProperty("model_version") String version, int dimension,
                            Boolean normalized, int count, float[][] embeddings) {}
}
