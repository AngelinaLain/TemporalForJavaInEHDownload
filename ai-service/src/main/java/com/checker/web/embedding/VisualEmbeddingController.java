package com.checker.web.embedding;

import com.checker.dto.VisualEmbedding;
import com.checker.service.embedding.VisualEmbeddingService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/** 提供本地视觉模型状态查询和单张图片的向量生成接口。 */
@RestController
@RequestMapping("/api/ai/embedding")
public class VisualEmbeddingController {
    private final VisualEmbeddingService embeddingService;

    /**
     * 注入视觉向量服务。
     *
     * @param embeddingService 视觉向量服务
     */
    public VisualEmbeddingController(VisualEmbeddingService embeddingService) {
        this.embeddingService = embeddingService;
    }

    /**
     * 返回模型开关及文件可用情况，不在查询状态时加载模型。
     *
     * @return 模型启用状态、文件可用性、版本与路径等信息
     */
    @GetMapping("/status")
    public Map<String, Object> status() {
        return embeddingService.status();
    }

    /**
     * 接收图片并交给本地模型，分别报告参数错误、模型未就绪和推理异常。
     *
     * @return 视觉向量或错误说明的响应；参数错误返回 400，模型未就绪返回 503，推理失败返回 500
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> embed(@RequestPart("image") MultipartFile image) {
        try {
            VisualEmbedding embedding = embeddingService.embed(image.getBytes());
            return ResponseEntity.ok(embedding);
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
        } catch (IllegalStateException exception) {
            return ResponseEntity.status(503).body(Map.of("error", exception.getMessage()));
        } catch (Exception exception) {
            return ResponseEntity.internalServerError().body(Map.of("error", "视觉向量生成失败"));
        }
    }
}
