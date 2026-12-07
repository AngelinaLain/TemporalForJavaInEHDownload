package com.checker.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 完成 Pixiv OAuth 授权流程的请求体。
 *
 * <p>授权码有效期很短，且不会回传给浏览器。</p>
 *
 * @param state             OAuth 流程的 state，用于校验回调归属
 * @param authorizationCode Pixiv 返回的授权码，最长 2048 个字符
 */
public record PixivOAuthCompleteRequest(@NotBlank String state,
                                       @NotBlank @Size(max = 2048) String authorizationCode) { }
