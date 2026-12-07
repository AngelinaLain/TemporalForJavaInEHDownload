package com.checker.manager.search;

import com.checker.dto.RssSearchItem;
import com.checker.dto.RssSearchPage;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import java.net.URI;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.regex.Pattern;

/** 只提取源站检索列表；错误页或登录页绝不能推进补查游标。 */
public final class EhSearchPageParser {
    /** 从检索结果中匹配画廊详情页 URL，捕获 GID 与 token。 */
    private static final Pattern GALLERY = Pattern.compile("https://e-hentai\\.org/g/(\\d+)/([a-zA-Z0-9]+)/?");
    /** 解析列表发布时间所用的日期格式。 */
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private EhSearchPageParser() {}

    /**
     * 校验分页地址必须是 EH 本站的 HTTPS 首页地址，并返回其 ASCII 形式。
     *
     * @param url 待校验的分页地址
     * @return 规范化后的 ASCII 地址
     * @throws IllegalArgumentException 地址协议、主机、端口、路径或片段不符合要求时抛出
     */
    public static String validateCursor(String url) {
        URI uri = URI.create(url);
        if (!"https".equals(uri.getScheme()) || !"e-hentai.org".equals(uri.getHost())
                || uri.getUserInfo() != null || uri.getPort() != -1 || !"/".equals(uri.getPath()) || uri.getFragment() != null) {
            throw new IllegalArgumentException("非法 EH 分页地址");
        }
        return uri.toASCIIString();
    }

    /**
     * 解析检索结果页，提取条目与下一页地址；无法确认结果时抛错以阻止推进游标。
     *
     * @param html 页面 HTML
     * @param url  当前页地址
     * @return 本页条目与下一页信息，没有下一页时下一页地址为空
     * @throws IllegalArgumentException 当前页或下一页地址非法时抛出
     * @throws IllegalStateException    缺少发布时间、无法识别结果或分页游标重复时抛出
     */
    public static RssSearchPage parse(String html, String url) {
        validateCursor(url);
        var doc = Jsoup.parse(html, url);
        var items = new LinkedHashMap<Long, RssSearchItem>();
        for (Element title : doc.select(".glink")) {
            Element anchor = title.closest("a[href]");
            if (anchor == null) continue;
            var match = GALLERY.matcher(anchor.absUrl("href"));
            if (!match.matches()) continue;
            Element row = anchor;
            while (row != null && !row.tagName().equals("body") && row.selectFirst("[id^=posted_]") == null) row = row.parent();
            Element posted = row == null || row.tagName().equals("body") ? null : row.selectFirst("[id^=posted_]");
            if (posted == null) throw new IllegalStateException("检索结果缺少发布时间，停止推进补查游标");
            long timestamp = LocalDateTime.parse(posted.text().trim(), DATE).toInstant(ZoneOffset.UTC).toEpochMilli();
            long gid = Long.parseLong(match.group(1));
            items.putIfAbsent(gid, new RssSearchItem(gid, match.group(2), anchor.absUrl("href"), title.text(), timestamp));
        }
        if (items.isEmpty() && !doc.text().toLowerCase().contains("no hits found")) {
            throw new IllegalStateException("未识别到有效检索结果或明确空结果，可能登录失效、限流或页面结构变化");
        }
        Element next = doc.selectFirst("#unext[href]");
        String nextUrl = next == null || next.attr("href").equals("#") ? null : next.absUrl("href");
        if (nextUrl != null && !nextUrl.isBlank()) {
            validateCursor(nextUrl);
            if (nextUrl.equals(url)) throw new IllegalStateException("源站返回重复分页游标");
        } else nextUrl = null;
        return new RssSearchPage(items.values().stream().toList(), nextUrl, nextUrl == null);
    }
}
