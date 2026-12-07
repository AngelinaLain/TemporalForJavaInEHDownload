package com.checker.model.dto.ai;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * 接收用户新增或修改模型供应商时填写的地址、密钥、权限和并发设置。
 *
 * @param name 供应商名称，用于界面展示
 * @param scope 供应商范围：LOCAL 本地或 REMOTE 远程
 * @param baseUrl OpenAI 兼容接口的基础地址
 * @param apiKey 访问密钥；修改时留空表示沿用已保存的密钥
 * @param defaultModel 默认模型名，可为空，表示使用接口端默认模型
 * @param allowTextMetadata 是否允许把标题、标签等文本元数据发送给该供应商
 * @param allowVisualInput 是否允许把封面等图片发送给该供应商
 * @param requestTimeoutSeconds 单次请求超时秒数，取值 5 至 600，可为空
 * @param maxConcurrency 最大并发请求数，取值 1 至 32，可为空
 * @param enabled 是否启用该供应商
 */
public record AiProviderRequest(
        @NotBlank String name,
        @NotBlank String scope,
        @NotBlank String baseUrl,
        String apiKey,
        String defaultModel,
        Boolean allowTextMetadata,
        Boolean allowVisualInput,
        @Min(5) @Max(600) Integer requestTimeoutSeconds,
        @Min(1) @Max(32) Integer maxConcurrency,
        Boolean enabled) {
}
