package com.checker.model.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record PixivOAuthStartRequest(@NotBlank @Size(max = 128) String accountName,
                                    @Min(0) @Max(1000) Integer priority,
                                    Boolean enabled, Long accountId) { }
