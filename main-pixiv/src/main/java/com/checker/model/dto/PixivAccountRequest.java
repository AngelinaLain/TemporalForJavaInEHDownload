package com.checker.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

public record PixivAccountRequest(@NotBlank @Size(max = 128) String accountName,
                                  String refreshToken, @Min(0) @Max(1000) Integer priority,
                                  Boolean enabled) { }
