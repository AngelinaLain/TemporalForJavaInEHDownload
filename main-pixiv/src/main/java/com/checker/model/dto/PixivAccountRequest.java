package com.checker.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/**
 * 新增或修改 Pixiv 账号的请求体。
 *
 * @param accountName 账号显示名称，不能为空，最长 128 个字符
 * @param refreshToken Pixiv refresh token，新增时必填，修改时为空表示保持不变
 * @param priority     轮转优先级，取值 0-1000，数值越小越优先
 * @param enabled      是否启用该账号
 */
public record PixivAccountRequest(@NotBlank @Size(max = 128) String accountName,
                                  String refreshToken, @Min(0) @Max(1000) Integer priority,
                                  Boolean enabled) { }
