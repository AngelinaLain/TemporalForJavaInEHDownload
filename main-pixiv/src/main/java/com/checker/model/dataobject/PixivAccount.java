package com.checker.model.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * Pixiv 账号实体，对应 {@code pixiv_accounts} 表。
 *
 * <p>refresh token 加密存储，账号按优先级参与请求轮转。</p>
 */
@Data
@TableName("pixiv_accounts")
public class PixivAccount {
    /** 账号主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    private String accountName;
    /** Pixiv 站点用户 ID。 */
    private String pixivUserId;
    /** Pixiv 站点用户名。 */
    private String pixivUserName;
    /** 加密后的 refresh token。 */
    private String encryptedRefreshToken;
    /** 账号状态，取值 ACTIVE、RATE_LIMITED、EXPIRED。 */
    private String status;
    /** 限流冷却截止时间，为空表示无冷却。 */
    private LocalDateTime cooldownUntil;
    /** 轮转优先级，数值越小越优先。 */
    private Integer priority;
    /** 累计请求次数。 */
    private Long totalRequests;
    private LocalDateTime lastUsedAt;
    private String lastError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
