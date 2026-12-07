package com.checker.web.ai;

import com.checker.manager.ai.DynamicAiClient;
import com.checker.model.dto.DynamicAiRequest;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** 接收主服务传来的动态供应商配置，查询模型列表或执行一次模型调用。 */
@RestController
@RequestMapping("/api/ai/dynamic")
public class DynamicAiController {
    private final DynamicAiClient client;

    /**
     * 注入动态供应商客户端。
     *
     * @param client 动态供应商客户端
     */
    public DynamicAiController(DynamicAiClient client) {
        this.client = client;
    }

    /**
     * 测试目标模型服务并返回可选模型，连接异常时只返回统一说明。
     *
     * @return 模型列表或错误说明的响应；参数错误返回 400，连接失败返回 503
     */
    @PostMapping("/models")
    public ResponseEntity<?> models(@RequestBody DynamicAiRequest request) {
        try {
            List<String> models = client.models(request.baseUrl(), request.apiKey(), request.timeoutSeconds());
            return ResponseEntity.ok(Map.of("models", models));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
        } catch (Exception exception) {
            return ResponseEntity.status(503).body(Map.of("error", "无法连接模型服务"));
        }
    }

    /**
     * 调用选定模型，区分参数错误与服务不可用，避免把远端异常详情返回调用方。
     *
     * @return 模型正文或错误说明的响应；参数错误返回 400，调用失败返回 503
     */
    @PostMapping("/chat")
    public ResponseEntity<?> chat(@RequestBody DynamicAiRequest request) {
        try {
            return ResponseEntity.ok(Map.of("content", client.chat(request)));
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().body(Map.of("error", exception.getMessage()));
        } catch (Exception exception) {
            return ResponseEntity.status(503).body(Map.of("error", "模型调用失败"));
        }
    }
}
