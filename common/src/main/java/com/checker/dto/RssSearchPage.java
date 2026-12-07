package com.checker.dto;

import java.util.List;
/**
 * RSS 搜索的单页结果。
 *
 * @param items        本页画廊条目
 * @param nextUrl      下一页 URL，为空表示没有下一页
 * @param endOfResults 是否已到结果末尾
 */
public record RssSearchPage(List<RssSearchItem> items, String nextUrl, boolean endOfResults) {}
