package com.checker.dto;

/**
 * RSS 搜索结果中的单个画廊条目。
 *
 * @param gid         画廊 GID
 * @param token       画廊 URL 中的访问 token
 * @param url         画廊详情页 URL
 * @param title       画廊标题
 * @param publishedAt 发布时间戳（毫秒），缺失时为 {@code null}
 */
public record RssSearchItem(Long gid, String token, String url, String title, Long publishedAt) {}
