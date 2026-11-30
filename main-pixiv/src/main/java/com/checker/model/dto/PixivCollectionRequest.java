package com.checker.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record PixivCollectionRequest(@NotBlank @Size(max = 120) String name,
                                     @Size(max = 1000) String description) { }
