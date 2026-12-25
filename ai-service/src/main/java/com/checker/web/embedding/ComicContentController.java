package com.checker.web.embedding;

import com.checker.service.embedding.ImageAiClient;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

/** 内部凭据由 InternalAiApiInterceptor 校验。图片及 OCR 不进入第三方供应商。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/ai/embedding/content")
public class ComicContentController {
    private final ImageAiClient imageAi;

    @org.springframework.beans.factory.annotation.Value("${comic.vision.enabled:false}")
    private boolean workerEnabled;
    @org.springframework.beans.factory.annotation.Value("${ai.internal-token:}")
    private String token;

    private JsonNode worker(Object body) {
        if (!workerEnabled || token.isBlank()) throw new IllegalStateException("CPU 未配置");
        return exchangeWorker("http://comic-vision-worker:8090/v1/",token,body);
    }

    static JsonNode exchangeWorker(String base,String token,Object body) {
        var factory=new org.springframework.http.client.SimpleClientHttpRequestFactory() {
            @Override protected void prepareConnection(java.net.HttpURLConnection c,String method) throws java.io.IOException {
                super.prepareConnection(c,method);
                c.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(body==null ? 3000 : 90000);
        var http=new org.springframework.web.client.RestTemplate(
                new org.springframework.http.client.BufferingClientHttpRequestFactory(factory));
        var headers=new HttpHeaders();
        headers.set("X-AI-Internal-Token",token);
        if(body!=null) headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        return http.exchange(base+(body==null?"info":"page/analyze"),
                body==null?HttpMethod.GET:HttpMethod.POST,new HttpEntity<>(body,headers),JsonNode.class).getBody();
    }

    @GetMapping
    public JsonNode capabilities() {
        var content=imageAi.comic("info", null).path("content");
        if(workerEnabled && content instanceof com.fasterxml.jackson.databind.node.ObjectNode caps) {
            try { caps.set("cpu",worker(null)); }
            catch(RuntimeException down) { caps.putObject("cpu").put("available",false); }
        }
        return content;
    }

    @PostMapping("/page")
    public JsonNode page(@RequestParam("image") MultipartFile file, @RequestParam("kind") String kind,
                         @RequestParam("pageNumber") int page, @RequestParam("language") String language,
                         @RequestParam("direction") String direction, @RequestParam(value="context",defaultValue="") String context,
                         @RequestParam(value="prompt",defaultValue="") String prompt)
            throws Exception {
        if (prompt.length()>8000) throw new IllegalArgumentException("prompt 不能超过 8000 字符");
        String route = switch (kind) {
            case "cpu", "qr" -> "cpu";
            case "ocr" -> "ocr";
            case "layout" -> "comic/layout";
            case "vision" -> "vision/describe";
            case "role" -> "vision/page-role";
            case "scene" -> "vision/scene";
            case "tracks" -> "vision/tracks";
            default -> throw new IllegalArgumentException("不支持的页面类型");
        };
        var form = new LinkedMultiValueMap<String,Object>();
        form.add("pageId", "p" + page);
        form.add("pageNumber", String.valueOf(page));
        form.add("direction", direction);
        form.add("language", language);
        if ("qr".equals(kind)) form.add("qrOnly","true");
        else if ("cpu".equals(kind)) {
            var options=context.split("/",-1);
            if(options.length!=2) throw new IllegalArgumentException("需要文字方向和模式");
            form.add("orientation",options[0]);
            form.add("mode",options[1]);
        } else form.add("context", context);
        if (!prompt.isBlank()) form.add("prompt", prompt);
        form.add("image", new ByteArrayResource(file.getBytes()) {
            @Override public String getFilename() { return "page.jpg"; }
        });
        return "cpu".equals(route) ? worker(form) : imageAi.comic(route,form);
    }

    @GetMapping("/runtime")
    public JsonNode runtimeSettings() {
        return imageAi.comic("content/runtime",null);
    }

    @PostMapping("/runtime")
    public JsonNode updateRuntime(@RequestBody JsonNode body) {
        if(!body.path("config").isObject() || !body.path("revision").isTextual() || body.toString().length()>8192)
            throw new IllegalArgumentException("运行配置不完整");
        return imageAi.comic("content/runtime/apply",body);
    }

    @PostMapping("/models/upload")
    public JsonNode uploadModel(@RequestBody JsonNode request) {
        if(!request.isObject() || request.path("data").asText("").length()>4194304)
            throw new IllegalArgumentException("模型分片过大");
        return imageAi.comic("content/models/upload",request);
    }

    @PostMapping("/compare")
    public JsonNode compare(@RequestBody JsonNode request) {
        if(!request.path("segments").isArray() || request.toString().length()>20000)
            throw new IllegalArgumentException("对照样本无效");
        return imageAi.comic("content/compare",request);
    }

    @PostMapping("/verify-claims")
    public JsonNode verifyClaims(@RequestBody JsonNode request) {
        var items=request.path("items");
        if(!items.isArray() || items.isEmpty() || items.size()>8)
            throw new IllegalArgumentException("每次核对 1 至 8 条事实");
        return imageAi.comic("content/verify-claims",request);
    }

    @PostMapping("/page-stream")
    public JsonNode classify(@RequestBody JsonNode request) {
        var pages=request.path("pages");
        if(!pages.isArray() || pages.isEmpty() || pages.size()>64)
            throw new IllegalArgumentException("页面序列需要 1 至 64 项");
        return imageAi.comic("content/page-stream",request);
    }

    @PostMapping("/semantic")
    public JsonNode semantic(@RequestBody JsonNode request) {
        var items=request.path("items");
        if(!items.isArray() || items.isEmpty() || items.size()>32)
            throw new IllegalArgumentException("语义批次需要 1 至 32 项");
        return imageAi.comic("embedding/semantic", request);
    }

    @PostMapping("/evaluate")
    public JsonNode evaluate(@RequestBody JsonNode request) {
        return imageAi.comic("content/evaluate", request);
    }

    @PostMapping("/summary")
    public JsonNode summary(@RequestBody JsonNode evidence) {
        if (!evidence.path("segments").isArray()) throw new IllegalArgumentException("segments 必须是数组");
        JsonNode prompt = evidence.path("prompt");
        if (!prompt.isMissingNode() && !prompt.isNull()) {
            if (!prompt.isTextual()) throw new IllegalArgumentException("prompt 必须是文本");
            if (prompt.asText().length()>8000) throw new IllegalArgumentException("prompt 不能超过 8000 字符");
        }
        return imageAi.comic("content/summarize", evidence);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,String>> failed(Exception failure) {
        if (failure instanceof IllegalArgumentException invalid) {
            String message = invalid.getMessage() == null ? "请求参数错误" : invalid.getMessage();
            return ResponseEntity.badRequest().body(Map.of("error",message));
        }
        int code = failure instanceof RestClientResponseException r ? r.getStatusCode().value() : 503;
        return ResponseEntity.status(code).body(Map.of("error","本地正文模型不可用或证据不足"));
    }
}
