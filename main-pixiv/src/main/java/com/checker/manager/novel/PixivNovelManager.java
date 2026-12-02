package com.checker.manager.novel;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.checker.dao.PixivNovelMapper;
import com.checker.dao.PixivSubscriptionItemMapper;
import com.checker.model.dataobject.PixivNovel;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.List;

@Component
public class PixivNovelManager {
    private final JdbcTemplate jdbc;
    private final PixivNovelMapper mapper;
    private final ObjectMapper json;
    private final PixivSubscriptionItemMapper subscriptionItems;

    public PixivNovelManager(JdbcTemplate jdbc, PixivNovelMapper mapper, ObjectMapper json,
                             PixivSubscriptionItemMapper subscriptionItems) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.json = json;
        this.subscriptionItems = subscriptionItems;
    }

    public List<PixivNovel> list(int limit) {
        return mapper.selectList(new LambdaQueryWrapper<PixivNovel>().orderByDesc(PixivNovel::getUpdatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }

    public PixivNovel get(long novelId) {
        return mapper.selectOne(new LambdaQueryWrapper<PixivNovel>().eq(PixivNovel::getNovelId, novelId));
    }

    public List<PixivNovel> gallery(int page, int size, String keyword) {
        int safePage = Math.max(1, page), safeSize = Math.max(1, Math.min(size, 100));
        LambdaQueryWrapper<PixivNovel> query = new LambdaQueryWrapper<PixivNovel>()
                .eq(PixivNovel::getStatus, "IMPORTED").orderByDesc(PixivNovel::getUpdatedAt);
        if (keyword != null && !keyword.isBlank()) query.like(PixivNovel::getTitle, keyword.trim());
        return mapper.selectList(query.last("LIMIT " + safeSize + " OFFSET " + ((long) (safePage - 1) * safeSize)));
    }

    public List<ImportEvent> events(long novelId) {
        return jdbc.query("SELECT status,message,created_at FROM pixiv_import_events WHERE novel_id=? " +
                "ORDER BY id DESC LIMIT 100", (rs, row) -> new ImportEvent(rs.getString("status"),
                rs.getString("message"), rs.getTimestamp("created_at").toLocalDateTime()), novelId);
    }

    private void event(long novelId, String status, String message) {
        jdbc.update("INSERT INTO pixiv_import_events(novel_id,status,message) VALUES (?,?,?)", novelId, status, message);
    }

    public record ImportEvent(String status, String message, java.time.LocalDateTime createdAt) { }

    public void fetching(long novelId) {
        jdbc.update("INSERT INTO pixiv_novels (novel_id,title,status) VALUES (?,?,?) " +
                "ON DUPLICATE KEY UPDATE status = 'FETCHING', last_error = NULL", novelId, "Pixiv #" + novelId, "FETCHING");
        event(novelId, "FETCHING", "开始抓取小说");
    }

    public void save(PixivCrawlActivity.Novel novel, String seriesTitle) {
        if (novel.novelId() <= 0 || novel.title() == null) throw new IllegalArgumentException("Invalid novel metadata");
        String tags;
        try { tags = json.writeValueAsString(novel.tags() == null ? List.of() : novel.tags()); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("Invalid tags", e); }
        jdbc.update("INSERT INTO pixiv_novels (novel_id,series_id,series_title,series_order,title,author_id,author_name,caption,tags,text_length,cover_url,status) " +
                        "VALUES (?,?,?,?,?,?,?,?,?,?,?,'FETCHING') ON DUPLICATE KEY UPDATE series_id=VALUES(series_id), " +
                        "series_title=VALUES(series_title), series_order=VALUES(series_order), title=VALUES(title), " +
                        "author_id=VALUES(author_id), author_name=VALUES(author_name), caption=VALUES(caption), " +
                        "tags=VALUES(tags), text_length=VALUES(text_length), cover_url=VALUES(cover_url), status='FETCHING', last_error=NULL",
                novel.novelId(), novel.seriesId(), seriesTitle, novel.seriesOrder(), novel.title(), novel.authorId(),
                novel.authorName(), novel.caption(), tags, novel.content() == null ? 0 : novel.content().length(), novel.coverUrl());
        event(novel.novelId(), "FETCHING", "已获取正文与元数据");
    }

    public void status(List<PixivCrawlActivity.Novel> novels, String status) {
        for (PixivCrawlActivity.Novel novel : novels) {
            jdbc.update("UPDATE pixiv_novels SET status=? WHERE novel_id=?", status, novel.novelId());
            event(novel.novelId(), status, "PACKAGING".equals(status) ? "正在生成 EPUB" : "正在写入归档并等待 Komga 索引");
        }
    }

    public void imported(List<PixivCrawlActivity.Novel> novels, String path, String bookId) {
        for (PixivCrawlActivity.Novel novel : novels) {
            jdbc.update("UPDATE pixiv_novels SET status='IMPORTED', archive_path=?, komga_book_id=?, last_error=NULL WHERE novel_id=?",
                    path, bookId, novel.novelId());
            event(novel.novelId(), "IMPORTED", "已入库 Komga：" + bookId);
            subscriptionItems.statusByNovel(novel.novelId(), "IMPORTED");
        }
    }

    public List<String> mergedSeriesPaths(long seriesId) {
        return jdbc.queryForList("SELECT DISTINCT archive_path FROM pixiv_novels WHERE series_id=? " +
                "AND archive_path IS NOT NULL AND archive_path LIKE ?", String.class,
                seriesId, "%[pixiv-s" + seriesId + "]%.epub");
    }

    public void failed(long novelId, String error) {
        jdbc.update("UPDATE pixiv_novels SET status='FAILED', last_error=? WHERE novel_id=?",
                error == null ? "Unknown failure" : error.substring(0, Math.min(error.length(), 2000)), novelId);
        event(novelId, "FAILED", error == null ? "Unknown failure" : error.substring(0, Math.min(error.length(), 2000)));
        subscriptionItems.statusByNovel(novelId, "FAILED");
    }

    public void failedSeries(long seriesId) { subscriptionItems.statusBySeries(seriesId, "FAILED"); }
}
