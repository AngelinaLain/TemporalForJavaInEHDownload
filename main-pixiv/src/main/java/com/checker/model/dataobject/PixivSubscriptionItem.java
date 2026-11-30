package com.checker.model.dataobject;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class PixivSubscriptionItem {
    private Long subscriptionId;
    private Long novelId;
    private Long seriesId;
    private String title;
    private String status;
    private LocalDateTime discoveredAt;
    private LocalDateTime updatedAt;
}
