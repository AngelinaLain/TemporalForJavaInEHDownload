package com.checker.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class PixivDashboardService {
    private final JdbcTemplate jdbc;

    public PixivDashboardService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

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

    private record NovelCounts(long total, long imported, long inProgress, long failed, long discovered) { }
    private record SubscriptionCounts(long total, long active) { }
    public record RecentNovel(long novelId, String title, String authorName, String status,
                              LocalDateTime updatedAt) { }
    public record Summary(long total, long imported, long inProgress, long failed, long discovered,
                          long assigned, long collections, long subscriptions, long activeSubscriptions,
                          List<RecentNovel> recent) { }
}
