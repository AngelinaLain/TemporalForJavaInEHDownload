package com.checker.model.dto.rss;

import com.checker.dto.SearchOptions;
import lombok.Data;
import java.util.List;

/**
 * RSS 订阅的保存请求参数，负责校验名称、检索表达式与补查节奏，并把关键词标签合并写入检索选项。
 */
@Data
public class RssSubscriptionRequest {
    /** 订阅名称，1–100 个字符。 */
    private String name;
    /** 附加关键词，与标签合并成检索表达式。 */
    private String keyword = "";
    /** 检索标签列表。 */
    private List<String> tags = List.of();
    /** 合并后写入的检索选项。 */
    private SearchOptions searchOptions = new SearchOptions();
    /** 检查间隔（分钟），取值 5–1440。 */
    private int intervalMinutes = 15;
    private boolean enabled = true;
    /** 是否自动下载检索到的画廊。 */
    private boolean autoDownload = true;
    /** 是否把结果收进画廊合集。 */
    private boolean collectionEnabled;
    /** 目标画廊合集主键，未启用合集时置空。 */
    private Long collectionId;
    /** 首次抓取策略，取值 NEW_ONLY 或 CURRENT。 */
    private String initialMode = "NEW_ONLY";
    /** 首次抓取回溯的历史天数，取值 1–365。 */
    private int historyDays = 7;
    /** 补查间隔（小时），取值 1–168。 */
    private int backfillIntervalHours = 6;
    /** 单次补查最大页数，取值 1–100。 */
    private int maxBackfillPages = 10;

    /**
     * 校验并规范化订阅参数，把标签与关键词合并写入检索选项。
     *
     * @throws IllegalArgumentException 名称、合集、检索表达式、检查间隔、补查参数、分类评分、页数范围或语言不合法时抛出
     */
    public void validate() {
        if (name == null || name.isBlank() || name.length() > 100) throw new IllegalArgumentException("订阅名称需为 1–100 个字符");
        name = name.trim();
        if (collectionEnabled && (collectionId == null || collectionId <= 0)) throw new IllegalArgumentException("请选择或新建一个画廊合集");
        if (!collectionEnabled) collectionId = null;
        keyword = keyword == null ? "" : keyword.trim();
        tags = tags == null ? List.of() : tags.stream().filter(s -> s != null && !s.isBlank()).map(String::trim).distinct().toList();
        String merged = String.join(" ", tags) + (keyword.isEmpty() ? "" : " " + keyword);
        if (merged.isBlank() || merged.length() > 2000) throw new IllegalArgumentException("请填写关键词或标签，检索表达式最长 2000 字符");
        if (searchOptions == null) searchOptions = new SearchOptions();
        searchOptions.setKeyword(merged.trim());
        searchOptions.setGalleryUrls(null);
        if (intervalMinutes < 5 || intervalMinutes > 1440) throw new IllegalArgumentException("检查间隔应为 5–1440 分钟");
        if (maxBackfillPages < 1 || maxBackfillPages > 100 || backfillIntervalHours < 1 || backfillIntervalHours > 168) throw new IllegalArgumentException("补查页数应为 1–100，间隔应为 1–168 小时");
        if (!List.of("NEW_ONLY", "CURRENT").contains(initialMode) || historyDays < 1 || historyDays > 365) throw new IllegalArgumentException("首次策略无效；历史范围应为 1–365 天");
        Integer cats = searchOptions.getFilterCats(), rating = searchOptions.getMinimumRating();
        if (cats != null && (cats < 0 || cats > 1023) || rating != null && (rating < 1 || rating > 5)) throw new IllegalArgumentException("分类或评分参数无效");
        Integer min = searchOptions.getPageAtLeast(), max = searchOptions.getPageAtMost();
        if (min != null && min < 0 || max != null && max < 0 || min != null && max != null && max > 0 && min > max) throw new IllegalArgumentException("页数范围无效");
        if (searchOptions.getLanguage() != null && !List.of("", "chinese", "japanese", "english").contains(searchOptions.getLanguage())) throw new IllegalArgumentException("语言参数无效");
    }
}
