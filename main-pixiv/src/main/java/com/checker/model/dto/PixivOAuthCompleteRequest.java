package com.checker.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The authorization code is short lived and is never returned to the browser. */
public record PixivOAuthCompleteRequest(@NotBlank String state,
                                       @NotBlank @Size(max = 2048) String authorizationCode) { }
