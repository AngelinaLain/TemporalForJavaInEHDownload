package com.checker.temporal.activity;

import com.checker.dto.RssSearchPage;
import com.checker.dto.SearchOptions;
import io.temporal.activity.ActivityInterface;

/**
 * 定义抓取节点按 RSS 搜索结果分页采集画廊条目的任务。
 */
@ActivityInterface
public interface RssScraperActivity {
    /**
     * 抓取一页 EHentai RSS 搜索结果。
     *
     * @param options    搜索条件
     * @param currentUrl 当前页 URL，为空时从搜索条件构建首页
     * @return 本页条目、下一页 URL 与结束标记
     */
    RssSearchPage scrapeRssSearchPage(SearchOptions options, String currentUrl);
}
