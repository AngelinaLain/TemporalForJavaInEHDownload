package com.checker.common.temporal.pixiv;

/**
 * 定义 Pixiv 抓取相关 Temporal 任务队列、活动名称等常量。
 */
public final class PixivTasks {
    /** Pixiv 抓取流程所在的任务队列名称。 */
    public static final String CRAWL_QUEUE = "pixiv-crawl-queue";
    /** Pixiv 服务端提供的活动队列名称。 */
    public static final String JAVA_QUEUE = "pixiv-service-queue";
    /** 校验 Pixiv 刷新令牌的活动名称。 */
    public static final String VERIFY_TOKEN = "verify_pixiv_token";
    /** 搜索 Pixiv 小说的活动名称。 */
    public static final String SEARCH_NOVELS = "search_pixiv_novels";
    /** 拉取 Pixiv 系列章节的活动名称。 */
    public static final String FETCH_SERIES = "fetch_pixiv_series";
    /** 拉取 Pixiv 小说正文的活动名称。 */
    public static final String FETCH_NOVEL = "fetch_pixiv_novel";
    public static final String STAGE_CHAPTER = "stage_pixiv_chapter";
    /** 查询 Pixiv 小说元数据的活动名称。 */
    public static final String LOOKUP_NOVEL = "lookup_pixiv_novel";
    private PixivTasks() { }
}
