package com.checker.search;

import com.checker.dto.SearchOptions;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 构造 EHentai 搜索查询串，供交互搜索、RSSHub 路由与补扫任务共用。
 *
 * <p>查询串中的语言与分类过滤条件与站点高级搜索保持一致。</p>
 */
public final class EhSearchQueryBuilder {
    private EhSearchQueryBuilder() {}

    /**
     * 按搜索条件拼装 EHentai 高级搜索的查询串（不含问号）。
     *
     * @param options 搜索条件，关键字为空时仅按过滤项查询
     * @return 形如 {@code f_search=...&f_cats=...} 的查询串
     */
    public static String query(SearchOptions options) {
        String keyword = options.getKeyword() == null ? "" : options.getKeyword().trim();
        if (options.getLanguage() != null && !options.getLanguage().isBlank()) {
            keyword += " language:\"" + options.getLanguage().trim() + "\"";
        }
        StringBuilder query = new StringBuilder("f_search=").append(encode(keyword.trim()))
                .append("&f_cats=").append(options.getFilterCats() == null ? 0 : options.getFilterCats())
                .append("&advsearch=1");
        if (options.getMinimumRating() != null && options.getMinimumRating() > 1) query.append("&f_srdd=").append(options.getMinimumRating());
        if (options.getPageAtLeast() != null && options.getPageAtLeast() > 0) query.append("&f_spf=").append(options.getPageAtLeast());
        if (options.getPageAtMost() != null && options.getPageAtMost() > 0) query.append("&f_spt=").append(options.getPageAtMost());
        flag(query, "f_sh", options.getSearchExpungedGalleries());
        flag(query, "f_sto", options.getShowOnlyWithTorrents());
        flag(query, "f_sfl", options.getDisableLanguageFilter());
        flag(query, "f_sfu", options.getDisableUploaderFilter());
        flag(query, "f_sft", options.getDisableTagsFilter());
        return query.toString();
    }

    /**
     * 生成 EHentai 搜索页的完整 URL。
     *
     * @param options 搜索条件
     * @return 可直接访问的搜索页 URL
     */
    public static String searchUrl(SearchOptions options) { return "https://e-hentai.org/?" + query(options); }

    /**
     * 生成 RSSHub 的 EHentai 搜索路由路径，整段查询需再编码一层。
     *
     * @param options 搜索条件
     * @return 以 {@code /ehentai/search/} 开头的路由路径
     */
    public static String rssRoute(SearchOptions options) {
        // The entire source query is one route segment; % inside its values needs another encoding layer.
        return "/ehentai/search/" + encode(query(options)) + "/0/bittorrent=false&embed_thumb=false";
    }

    /**
     * 对文本做 URL 编码，并把加号还原为 {@code %20} 以适配路由片段。
     *
     * @param text 待编码文本
     * @return 编码后的文本
     */
    public static String encode(String text) { return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20"); }
    private static void flag(StringBuilder query, String name, Boolean enabled) {
        if (Boolean.TRUE.equals(enabled)) query.append('&').append(name).append("=on");
    }
}
