package com.checker.model.dataobject;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * Pixiv 订阅明细实体，记录订阅发现的作品及其导入状态。
 */
@Data
public class PixivSubscriptionItem {
    /** 所属订阅主键。 */
    private Long subscriptionId;
    /** Pixiv 作品 ID。 */
    private Long novelId;
    /** 所属系列 ID，可为空。 */
    private Long seriesId;
    private String title;
    /** 导入状态，取值 DISCOVERED、PENDING、IMPORTING、IMPORTED、FAILED。 */
    private String status;
    /** 首次发现时间。 */
    private LocalDateTime discoveredAt;
    private LocalDateTime updatedAt;
}
