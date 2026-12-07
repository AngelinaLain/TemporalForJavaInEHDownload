package com.checker.manager.search;

import com.checker.infrastructure.network.EhNetworkClient;
import com.checker.search.EhSearchQueryBuilder;
import com.checker.dto.RssSearchPage;
import com.checker.dto.SearchOptions;
import org.springframework.stereotype.Component;

/**
 * 按搜索条件抓取 EH 检索结果页，并把分页地址校验与解析交给页面解析器。
 */
@Component
public class RssSearchManager {
    private final EhNetworkClient client;
    /**
     * 注入 EH 网络客户端。
     *
     * @param client EH 网络客户端
     */
    public RssSearchManager(EhNetworkClient client) { this.client = client; }
    /**
     * 抓取检索结果页：无游标时按条件生成地址，有游标时校验后沿用。
     *
     * @param options    搜索条件
     * @param currentUrl 当前分页地址，为空表示首次抓取
     * @return 解析后的检索结果页
     * @throws IllegalArgumentException 分页地址不符合要求时抛出
     * @throws IllegalStateException    结果无法识别或分页游标重复时抛出
     */
    public RssSearchPage scrapeRssSearchPage(SearchOptions options, String currentUrl) {
        String url = currentUrl == null ? EhSearchQueryBuilder.searchUrl(options) : EhSearchPageParser.validateCursor(currentUrl);
        return EhSearchPageParser.parse(client.getHtml(url), url);
    }
}
