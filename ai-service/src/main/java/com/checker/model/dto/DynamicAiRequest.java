package com.checker.model.dto;

import java.util.List;

/**
 * 一次动态模型调用的参数，包含目标服务、模型、提示词和可选图片。
 *
 * @param baseUrl OpenAI 兼容接口的基础地址
 * @param apiKey 访问密钥
 * @param model 模型名称
 * @param prompt 提示词
 * @param images 随请求发送的图片列表，可为空
 * @param temperature 采样温度，可为空，表示使用模型默认值
 * @param timeoutSeconds 请求超时秒数，可为空，表示使用默认超时
 */
public record DynamicAiRequest(String baseUrl, String apiKey, String model, String prompt,
                               List<ImageInput> images, Double temperature, Integer timeoutSeconds) {
    /**
     * 将图片类型和编码内容一起传递，供视觉模型请求组装使用。
     *
     * @param mimeType 图片的 MIME 类型，如 image/jpeg
     * @param base64 图片内容的 Base64 编码
     */
    public record ImageInput(String mimeType, String base64) {
    }
}
