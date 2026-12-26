package com.checker.model.dto;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.SearchOptions;
import java.util.List;

/**
 * Pixiv 搜索条件，供交互式搜索与持久化订阅共用。
 *
 * @param keyword      搜索关键词，可为空
 * @param tags         标签列表，可为空
 * @param authorId     作者 Pixiv 用户 ID，可为空
 * @param authorName   作者名称，可为空
 * @param searchTarget 搜索目标类型
 * @param sort         排序方式
 * @param offset       分页偏移量，从 0 开始
 */
public record PixivSearchFilterRequest(String keyword, List<String> tags, String authorId,
                                       String authorName, String searchTarget, String sort, int offset,
        SearchOptions options) {
    public PixivSearchFilterRequest(String keyword, List<String> tags, String authorId,
                                       String authorName, String searchTarget, String sort, int offset) {
        this(keyword, tags, authorId, authorName, searchTarget, sort, offset, null);
    }
}
