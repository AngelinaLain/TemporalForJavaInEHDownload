package com.checker.model.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("pixiv_accounts")
public class PixivAccount {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String accountName;
    private String pixivUserId;
    private String pixivUserName;
    private String encryptedRefreshToken;
    private String status;
    private LocalDateTime cooldownUntil;
    private Integer priority;
    private Long totalRequests;
    private LocalDateTime lastUsedAt;
    private String lastError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
