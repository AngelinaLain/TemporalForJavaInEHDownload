package com.checker.model.dataobject.ai;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 保存模型服务的连接地址、加密密钥和调用权限，供不同 AI 任务选择供应商。
 */
@Data
@TableName("ai_provider_configs")
public class AiProviderConfigEntity {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 供应商标识名称。 */
    private String name;
    /** 适用范围，区分通用与专用通道。 */
    private String scope;
    /** 调用协议，如 openai、anthropic。 */
    private String protocol;
    /** 接口基础地址。 */
    private String baseUrl;
    /** 加密后的 API Key，数据库中不保存明文。 */
    private String apiKeyEncrypted;
    /** 未显式指定模型时使用的默认模型名。 */
    private String defaultModel;
    /** 是否允许发送文字元数据。 */
    private Boolean allowTextMetadata;
    /** 是否允许发送图片。 */
    private Boolean allowVisualInput;
    /** 单次请求超时时间（秒）。 */
    private Integer requestTimeoutSeconds;
    /** 允许的最大并发请求数。 */
    private Integer maxConcurrency;
    /** 是否启用该供应商。 */
    private Boolean enabled;
    /** 创建时间。 */
    private Date createdAt;
    /** 更新时间。 */
    private Date updatedAt;
}
