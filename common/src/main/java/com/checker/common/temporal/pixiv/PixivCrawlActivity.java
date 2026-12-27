package com.checker.common.temporal.pixiv;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.List;
import java.util.Map;

/**
 * Pixiv 小说抓取活动的 Temporal 接口。
 *
 * <p>Java 与 Python 之间的 payload 统一使用 snake_case 字段名的 JSON。
 */
@ActivityInterface
public interface PixivCrawlActivity {
    /**
     * 校验 Pixiv 刷新令牌是否有效。
     *
     * @param request 校验请求
     * @return 校验结果，包含用户 ID 与用户名
     */
    @ActivityMethod(name = PixivTasks.VERIFY_TOKEN)
    VerifyResult verify(VerifyRequest request);
    /**
     * 按关键词、标签或作者搜索小说。
     *
     * @param request 搜索请求
     * @return 搜索结果，包含分页信息与小说列表
     */
    @ActivityMethod(name = PixivTasks.SEARCH_NOVELS)
    SearchResult search(SearchRequest request);
    /**
     * 拉取指定系列下的章节列表。
     *
     * @param request 系列请求
     * @return 系列信息与章节列表
     */
    @ActivityMethod(name = PixivTasks.FETCH_SERIES)
    SeriesResult fetchSeries(SeriesRequest request);
    /**
     * 按小说 ID 拉取完整正文。
     *
     * @param request 小说请求
     * @return 小说详情
     */
    @ActivityMethod(name = PixivTasks.FETCH_NOVEL)
    Novel fetchNovel(NovelRequest request);
    @ActivityMethod(name = "resolve_pixiv_illustrations")
    List<Illustration> illustrations(NovelRequest request);
    record Illustration(String marker, String url) { }

    @ActivityMethod(name = "compare_pixiv_illustrations")
    IllustrationLayout compareIllustrations(LayoutRequest request);

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record LayoutRequest(long novelId, String refreshToken, String batchId, boolean repair, boolean details) {}
    record IllustrationAnchor(String marker, int offset, String url) {}
    record IllustrationLayout(String digest, List<IllustrationAnchor> anchors) {}

    /** Import-only. The result is a receipt, never a chapter body. */
    @ActivityMethod(name = PixivTasks.STAGE_CHAPTER)
    long stageChapter(StageRequest request);

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record StageRequest(String parentRunId, long novelId, String refreshToken) { }

    /**
     * 按小说 ID 查询元数据，不读取正文。
     *
     * @param request 小说请求
     * @return 小说元数据
     */
    @ActivityMethod(name = PixivTasks.LOOKUP_NOVEL)
    Novel lookupNovel(NovelRequest request);

    /**
     * 校验刷新令牌的请求。
     *
     * @param refreshToken Pixiv 刷新令牌
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record VerifyRequest(String refreshToken) { }
    /**
     * 刷新令牌的校验结果。
     *
     * @param valid    令牌是否有效
     * @param userId   Pixiv 用户 ID
     * @param userName Pixiv 用户名
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record VerifyResult(boolean valid, String userId, String userName) { }
    /**
     * 小说搜索请求。
     *
     * @param keyword     搜索关键词
     * @param searchTarget 搜索目标（如标题与说明）
     * @param sort        排序方式
     * @param offset      结果偏移量
     * @param tags        标签过滤列表
     * @param authorId    作者 Pixiv ID
     * @param authorName  作者名
     * @param refreshToken Pixiv 刷新令牌
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record SearchRequest(String keyword, String searchTarget, String sort, int offset,
                         List<String> tags, String authorId, String authorName, String refreshToken,
                         SearchOptions options) {
        public SearchRequest(String keyword, String searchTarget, String sort, int offset, List<String> tags,
                             String authorId, String authorName, String refreshToken) {
            this(keyword, searchTarget, sort, offset, tags, authorId, authorName, refreshToken, null);
        }
    }

    /** Shared interactive and subscription filters. The nested JSON uses camelCase. */
    record SearchOptions(boolean anyTag, List<String> excludeTags, Integer minLength, Integer maxLength,
                         Integer minBookmarks, String kind) {
        public SearchOptions checked() {
            List<String> exclude = excludeTags == null ? List.of() : excludeTags.stream()
                    .filter(t -> t != null && !t.isBlank()).map(String::trim).distinct().toList();
            if (exclude.size() > 20 || exclude.stream().anyMatch(t -> t.length() > 128)
                    || minLength != null && minLength < 0 || maxLength != null && maxLength < 0
                    || minLength != null && maxLength != null && minLength > maxLength
                    || minBookmarks != null && minBookmarks < 0
                    || kind != null && !List.of("", "single", "series").contains(kind))
                throw new IllegalArgumentException("请检查排除标签、篇幅范围、收藏数和作品类型");
            return new SearchOptions(anyTag, exclude, minLength, maxLength, minBookmarks, kind);
        }
    }
    /**
     * 小说搜索结果。
     *
     * @param hasNext    是否还有下一页
     * @param nextOffset 下一页的偏移量
     * @param novels     本页小说列表
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record SearchResult(boolean hasNext, int nextOffset, List<Novel> novels, List<Author> authors, Integer scanned) {
        public SearchResult(boolean hasNext, int nextOffset, List<Novel> novels) {
            this(hasNext, nextOffset, novels, null, null);
        }
    }

    record Author(String id, String name, String account) { }
    /**
     * 系列拉取请求。
     *
     * @param seriesId     系列 ID
     * @param lastOrder    上次拉取到的章节序号，为空表示从头开始
     * @param refreshToken Pixiv 刷新令牌
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record SeriesRequest(long seriesId, Integer lastOrder, String refreshToken, boolean indexOnly) {
        public SeriesRequest(long seriesId, Integer lastOrder, String refreshToken) {
            this(seriesId, lastOrder, refreshToken, false);
        }
    }
    /**
     * 系列拉取结果。
     *
     * @param seriesId      系列 ID
     * @param seriesTitle   系列标题
     * @param totalNovels   系列内小说总数
     * @param hasNext       是否还有下一批章节
     * @param nextLastOrder 下一批章节的起始序号
     * @param chapters      章节列表
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record SeriesResult(long seriesId, String seriesTitle, int totalNovels, boolean hasNext,
                        Integer nextLastOrder, List<Chapter> chapters) { }
    /**
     * 系列中的单个章节。
     *
     * @param novelId     小说 ID
     * @param seriesOrder 章节序号
     * @param title       章节标题
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Chapter(long novelId, Integer seriesOrder, String title, List<String> tags,
                   String authorId, String authorName, String caption, Details details, String coverUrl) {
        public Chapter(long novelId, Integer seriesOrder, String title) {
            this(novelId, seriesOrder, title, null, null, null, null, null, null);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Details(Map<String, String> translations, Integer textLength, Integer bookmarkCount,
                   Integer viewCount, String publishedAt, String seriesTitle, Boolean original, String language) { }
    /**
     * 小说详情。
     *
     * @param novelId        小说 ID
     * @param title          小说标题
     * @param authorId       作者 Pixiv ID
     * @param authorName     作者名
     * @param tags           标签列表
     * @param caption        小说说明
     * @param seriesId       所属系列 ID，不在系列中时为空
     * @param seriesOrder    在系列中的章节序号，不在系列中时为空
     * @param content        小说正文
     * @param coverUrl       封面图片 URL
     * @param embeddedImages 正文中内嵌图片的映射，键为图片标识，值为图片地址
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Novel(long novelId, String title, String authorId, String authorName, List<String> tags,
                 String caption, Long seriesId, Integer seriesOrder, String content, String coverUrl,
                 Map<String, String> embeddedImages, Details details) {
        public Novel(long novelId, String title, String authorId, String authorName, List<String> tags,
                     String caption, Long seriesId, Integer seriesOrder, String content, String coverUrl,
                     Map<String, String> embeddedImages) {
            this(novelId, title, authorId, authorName, tags, caption, seriesId, seriesOrder,
                    content, coverUrl, embeddedImages, null);
        }
        /**
         * 构造不包含内嵌图片映射的小说详情。
         *
         * @param novelId     小说 ID
         * @param title       小说标题
         * @param authorId    作者 Pixiv ID
         * @param authorName  作者名
         * @param tags        标签列表
         * @param caption     小说说明
         * @param seriesId    所属系列 ID
         * @param seriesOrder 在系列中的章节序号
         * @param content     小说正文
         * @param coverUrl    封面图片 URL
         */
        public Novel(long novelId, String title, String authorId, String authorName, List<String> tags,
                     String caption, Long seriesId, Integer seriesOrder, String content, String coverUrl) {
            this(novelId, title, authorId, authorName, tags, caption, seriesId, seriesOrder,
                    content, coverUrl, Map.of());
        }
    }
    /**
     * 单篇小说的拉取或查询请求。
     *
     * @param novelId      小说 ID
     * @param refreshToken Pixiv 刷新令牌
     */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record NovelRequest(long novelId, String refreshToken) { }
}
