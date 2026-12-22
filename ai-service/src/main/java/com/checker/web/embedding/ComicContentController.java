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

    @GetMapping
    public JsonNode capabilities() {
        return imageAi.comic("info", null).path("content");
    }

    @PostMapping("/page")
    public JsonNode page(@RequestParam("image") MultipartFile file, @RequestParam("kind") String kind,
                         @RequestParam("pageNumber") int page, @RequestParam("language") String language,
                         @RequestParam("direction") String direction, @RequestParam(value="context",defaultValue="") String context)
            throws Exception {
        String route = switch (kind) {
            case "ocr" -> "ocr";
            case "layout" -> "comic/layout";
            case "vision" -> "vision/describe";
            default -> throw new IllegalArgumentException();
        };
        var form = new LinkedMultiValueMap<String,Object>();
        form.add("pageId", "p" + page);
        form.add("pageNumber", String.valueOf(page));
        form.add("direction", direction);
        form.add("language", language);
        form.add("context", context);
        form.add("image", new ByteArrayResource(file.getBytes()) {
            @Override public String getFilename() { return "page.jpg"; }
        });
        return imageAi.comic(route,form);
    }

    @PostMapping("/summary")
    public JsonNode summary(@RequestBody JsonNode evidence) {
        if (!evidence.path("segments").isArray()) throw new IllegalArgumentException();
        return imageAi.comic("content/summarize", evidence);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,String>> failed(Exception failure) {
        int code = failure instanceof RestClientResponseException r ? r.getStatusCode().value() : 503;
        return ResponseEntity.status(code).body(Map.of("error","本地正文模型不可用或证据不足"));
    }
}
