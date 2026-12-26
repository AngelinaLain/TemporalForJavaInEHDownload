package com.checker.model.dto;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.SearchOptions;
import java.util.List;

/**
 * 新增或修改 Pixiv 订阅的请求体。
 *
 * <p>SEARCH 类型订阅轮询匹配的作品；SERIES 类型订阅轮询系列下的作品目录。</p>
 *
 * @param name             订阅名称
 * @param scope            订阅范围，取值 SEARCH 或 SERIES
 * @param keyword          搜索关键词，SEARCH 类型使用
 * @param tags             标签列表，SEARCH 类型使用
 * @param authorId         作者 Pixiv 用户 ID
 * @param authorName       作者名称
 * @param searchTarget     搜索目标类型
 * @param seriesId         Pixiv 系列 ID，SERIES 类型使用
 * @param seriesTitle      系列标题
 * @param intervalMinutes  轮询间隔（分钟）
 * @param maxPages         单次轮询的最大页数
 * @param enabled          是否启用订阅
 * @param autoImport       是否自动导入发现的作品
 * @param initialMode      首次扫描模式
 * @param seriesImportMode 系列作品的导入模式
 * @param collectionId     目标收藏夹主键，可为空
 * @param selectedNovelIds 创建订阅时手工选中的作品 ID 列表
 */
public record PixivSubscriptionRequest(String name, String scope, String keyword, List<String> tags,
        String authorId, String authorName, String searchTarget, Long seriesId, String seriesTitle,
        Integer intervalMinutes, Integer maxPages, Boolean enabled, Boolean autoImport,
        String initialMode, String seriesImportMode, Long collectionId, List<Long> selectedNovelIds,
        SearchOptions options) {
    public PixivSubscriptionRequest(String name, String scope, String keyword, List<String> tags,
        String authorId, String authorName, String searchTarget, Long seriesId, String seriesTitle,
        Integer intervalMinutes, Integer maxPages, Boolean enabled, Boolean autoImport,
        String initialMode, String seriesImportMode, Long collectionId, List<Long> selectedNovelIds) {
        this(name, scope, keyword, tags, authorId, authorName, searchTarget, seriesId, seriesTitle,
                intervalMinutes, maxPages, enabled, autoImport, initialMode, seriesImportMode, collectionId,
                selectedNovelIds, null);
    }
}
