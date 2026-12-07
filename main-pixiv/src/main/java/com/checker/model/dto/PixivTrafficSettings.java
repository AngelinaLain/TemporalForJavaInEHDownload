package com.checker.model.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * Pixiv 请求流量设置。
 *
 * @param requestsPerMinute 每分钟请求数，取值 1-600
 * @param maxConcurrent     最大并发数，取值 1-8
 */
public record PixivTrafficSettings(
        @Min(1) @Max(600) int requestsPerMinute,
        @Min(1) @Max(8) int maxConcurrent) {
    /**
     * 校验流量参数取值范围。
     *
     * @throws IllegalArgumentException 参数超出允许范围时抛出
     */
    public PixivTrafficSettings {
        if (requestsPerMinute < 1 || requestsPerMinute > 600 || maxConcurrent < 1 || maxConcurrent > 8)
            throw new IllegalArgumentException("Pixiv 流量设置超出允许范围");
    }
}
