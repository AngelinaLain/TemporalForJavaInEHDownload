package com.checker.model.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 发起 Pixiv OAuth 授权流程的请求体。
 *
 * @param accountName 账号显示名称，不能为空，最长 128 个字符
 * @param priority     轮转优先级，取值 0-1000，数值越小越优先
 * @param enabled      是否启用该账号
 * @param accountId    已有账号主键，为空表示新建账号
 */
public record PixivOAuthStartRequest(@NotBlank @Size(max = 128) String accountName,
                                    @Min(0) @Max(1000) Integer priority,
                                    Boolean enabled, Long accountId) { }
