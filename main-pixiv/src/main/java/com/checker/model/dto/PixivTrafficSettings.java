package com.checker.model.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

public record PixivTrafficSettings(
        @Min(1) @Max(600) int requestsPerMinute,
        @Min(1) @Max(8) int maxConcurrent) {
    public PixivTrafficSettings {
        if (requestsPerMinute < 1 || requestsPerMinute > 600 || maxConcurrent < 1 || maxConcurrent > 8)
            throw new IllegalArgumentException("Pixiv traffic settings are outside the allowed range");
    }
}
