package com.checker.model.vo.ai;

import com.checker.model.dataobject.ai.AiProviderConfigEntity;


/**
 * 模型供应商视图对象，向前端返回可安全展示的配置信息。
 *
 * <p>密钥只以 {@code hasApiKey} 标记是否已配置，绝不返回密钥内容。</p>
 *
 * @param id                    供应商配置 ID
 * @param name                  供应商名称
 * @param scope                 配置作用域
 * @param protocol              调用协议
 * @param baseUrl               接口基础地址
 * @param hasApiKey             是否已配置 API 密钥
 * @param defaultModel          默认模型名称
 * @param allowTextMetadata     是否允许处理文本元数据
 * @param allowVisualInput      是否允许接收视觉输入
 * @param requestTimeoutSeconds 单次请求超时时间（秒）
 * @param maxConcurrency        最大并发请求数
 * @param enabled               是否启用
 */
public record AiProviderView(Long id, String name, String scope, String protocol, String baseUrl,
                             boolean hasApiKey, String defaultModel, Boolean allowTextMetadata,
                             Boolean allowVisualInput, Integer requestTimeoutSeconds,
                             Integer maxConcurrency, Boolean enabled) {
    /**
     * 把数据库中的供应商配置转换为可安全展示的视图对象，隐藏加密密钥。
     *
     * @param entity 供应商配置实体
     * @return 脱敏后的供应商视图对象
     */
    public static AiProviderView from(AiProviderConfigEntity entity) {
        return new AiProviderView(entity.getId(), entity.getName(), entity.getScope(), entity.getProtocol(),
                entity.getBaseUrl(), entity.getApiKeyEncrypted() != null && !entity.getApiKeyEncrypted().isBlank(),
                entity.getDefaultModel(), entity.getAllowTextMetadata(), entity.getAllowVisualInput(),
                entity.getRequestTimeoutSeconds(), entity.getMaxConcurrency(), entity.getEnabled());
    }
}
