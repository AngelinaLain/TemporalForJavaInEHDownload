package com.checker.service.activity;

import com.checker.dto.RssSearchPage;
import com.checker.dto.SearchOptions;
import com.checker.manager.search.RssSearchManager;
import com.checker.shared.Constants;
import com.checker.temporal.activity.RssScraperActivity;
import io.temporal.spring.boot.ActivityImpl;
import org.springframework.stereotype.Component;

/** 接收检索结果页抓取任务，保持跨服务活动契约独立于页面抓取实现。 */
@Component
@ActivityImpl(taskQueues = Constants.SCRAPER_TASK_QUEUE)
public class RssScraperActivityImpl implements RssScraperActivity {
    private final RssSearchManager search;

    /**
     * 注入检索结果页抓取管理器。
     *
     * @param search 检索结果页抓取管理器
     */
    public RssScraperActivityImpl(RssSearchManager search) {
        this.search = search;
    }

    /**
     * 抓取并解析检索结果页。
     *
     * @param options    搜索条件
     * @param currentUrl 当前分页地址，为空表示首次抓取
     * @return 解析后的检索结果页
     */
    @Override
    public RssSearchPage scrapeRssSearchPage(SearchOptions options, String currentUrl) {
        return search.scrapeRssSearchPage(options, currentUrl);
    }
}
