package com.checker.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 仪表盘统计服务，汇总作品、收藏夹与订阅的计数和最近作品。
 */
@Service
public class PixivDashboardService {
    private final JdbcTemplate jdbc;

    /**
     * 构造仪表盘统计服务。
     *
     * @param jdbc 数据库访问模板
     */
    public PixivDashboardService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /**
     * 统计首页所需的各项指标。
     *
     * @return 仪表盘统计汇总
     */
    public Summary summary() {
        NovelCounts novels = jdbc.queryForObject("SELECT COUNT(*) total, " +
                "COALESCE(SUM(status='IMPORTED'),0) imported, " +
                "COALESCE(SUM(status IN ('FETCHING','PACKAGING','WAITING_KOMGA')),0) in_progress, " +
                "COALESCE(SUM(status='FAILED'),0) failed, " +
                "COALESCE(SUM(status='DISCOVERED'),0) discovered FROM pixiv_novels",
                (rs, row) -> new NovelCounts(rs.getLong("total"), rs.getLong("imported"),
                        rs.getLong("in_progress"), rs.getLong("failed"), rs.getLong("discovered")));
        long assigned = jdbc.queryForObject("SELECT COUNT(DISTINCT novel_id) FROM pixiv_collection_items", Long.class);
        long collections = jdbc.queryForObject("SELECT COUNT(*) FROM pixiv_collections", Long.class);
        SubscriptionCounts subscriptions = jdbc.queryForObject("SELECT COUNT(*) total, " +
                "COALESCE(SUM(enabled=1),0) active FROM pixiv_subscriptions",
                (rs, row) -> new SubscriptionCounts(rs.getLong("total"), rs.getLong("active")));
        List<RecentNovel> recent = jdbc.query("SELECT novel_id,title,author_name,status,updated_at " +
                        "FROM pixiv_novels ORDER BY updated_at DESC, id DESC LIMIT 6",
                (rs, row) -> new RecentNovel(rs.getLong("novel_id"), rs.getString("title"),
                        rs.getString("author_name"), rs.getString("status"),
                        rs.getTimestamp("updated_at").toLocalDateTime()));
        return new Summary(novels.total(), novels.imported(), novels.inProgress(), novels.failed(),
                novels.discovered(), assigned, collections, subscriptions.total(), subscriptions.active(), recent);
    }

    /**
     * 作品状态计数。
     *
     * @param total      作品总数
     * @param imported   已导入数量
     * @param inProgress 进行中数量
     * @param failed     失败数量
     * @param discovered 已发现待处理数量
     */
    private record NovelCounts(long total, long imported, long inProgress, long failed, long discovered) { }
    /**
     * 订阅状态计数。
     *
     * @param total  订阅总数
     * @param active 启用中的订阅数
     */
    private record SubscriptionCounts(long total, long active) { }
    /**
     * 仪表盘展示的最近作品。
     *
     * @param novelId    作品 ID
     * @param title      作品标题
     * @param authorName 作者名
     * @param status     状态
     * @param updatedAt  更新时间
     */
    public record RecentNovel(long novelId, String title, String authorName, String status,
                              LocalDateTime updatedAt) { }
    /**
     * 仪表盘统计汇总。
     *
     * @param total               作品总数
     * @param imported            已导入数量
     * @param inProgress          进行中数量
     * @param failed              失败数量
     * @param discovered          已发现待处理数量
     * @param assigned            已归入收藏夹的作品数
     * @param collections         收藏夹总数
     * @param subscriptions       订阅总数
     * @param activeSubscriptions 启用中的订阅数
     * @param recent              最近作品列表
     */
    public record Summary(long total, long imported, long inProgress, long failed, long discovered,
                          long assigned, long collections, long subscriptions, long activeSubscriptions,
                          List<RecentNovel> recent) { }
}
