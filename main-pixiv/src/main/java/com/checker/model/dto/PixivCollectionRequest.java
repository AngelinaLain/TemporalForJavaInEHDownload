package com.checker.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 新增或修改 Pixiv 收藏夹的请求体。
 *
 * @param name        收藏夹名称，不能为空，最长 120 个字符
 * @param description 收藏夹描述，最长 1000 个字符
 */
public record PixivCollectionRequest(@NotBlank @Size(max = 120) String name,
                                     @Size(max = 1000) String description) { }
