package com.checker.model.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("pixiv_subscriptions")
public class PixivSubscription {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String scope;
    private String keyword;
    private String tags;
    private String authorId;
    private String authorName;
    private String searchTarget;
    private Long seriesId;
    private String seriesTitle;
    private Integer intervalMinutes;
    private Integer maxPages;
    private Boolean enabled;
    private Boolean autoImport;
    private String initialMode;
    private String seriesImportMode;
    private Boolean initialScanDone;
    private Long collectionId;
    private LocalDateTime nextPollAt;
    private LocalDateTime lastPollAt;
    private LocalDateTime lastSuccessAt;
    private String lastError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
