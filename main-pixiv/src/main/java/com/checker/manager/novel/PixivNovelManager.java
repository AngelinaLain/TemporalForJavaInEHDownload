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
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Pixiv 小说管理器，维护小说元数据、导入状态与导入事件流水。
 */
@Component
public class PixivNovelManager {
    /** JDBC 模板，用于状态更新与事件写入。 */
    private final JdbcTemplate jdbc;
    /** 小说表访问器。 */
    private final PixivNovelMapper mapper;
    /** JSON 序列化器，用于标签字段。 */
    private final ObjectMapper json;
    /** 订阅明细访问器，导入状态变化时回写订阅。 */
    private final PixivSubscriptionItemMapper subscriptionItems;

    /**
     * 构造小说管理器。
     *
     * @param jdbc              JDBC 模板
     * @param mapper            小说表访问器
     * @param json              JSON 序列化器
     * @param subscriptionItems 订阅明细访问器
     */
    public PixivNovelManager(JdbcTemplate jdbc, PixivNovelMapper mapper, ObjectMapper json,
                             PixivSubscriptionItemMapper subscriptionItems) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.json = json;
        this.subscriptionItems = subscriptionItems;
    }

    /**
     * 按更新时间倒序返回最近更新的小说。
     *
     * @param limit 返回条数，自动收敛到 1~200
     * @return 小说列表
     */
    public List<PixivNovel> list(int limit) {
        return mapper.selectList(new LambdaQueryWrapper<PixivNovel>().orderByDesc(PixivNovel::getUpdatedAt)
                .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }

    /**
     * 按作品 ID 查询小说。
     *
     * @param novelId Pixiv 作品 ID
     * @return 小说实体，不存在时为 {@code null}
     */
    public PixivNovel get(long novelId) {
        return mapper.selectOne(new LambdaQueryWrapper<PixivNovel>().eq(PixivNovel::getNovelId, novelId));
    }

    /** 批量查询检索结果的导入状态，以及仍归档为合并版的系列。 */
    public ImportStatus importStatus(List<Long> novelIds, List<Long> seriesIds) {
        Map<Long, String> statuses = novelIds.isEmpty() ? Map.of() : mapper.selectList(
                new LambdaQueryWrapper<PixivNovel>().in(PixivNovel::getNovelId, novelIds))
                .stream().collect(Collectors.toMap(PixivNovel::getNovelId, PixivNovel::getStatus));
        Set<Long> mergedSeriesIds = seriesIds.isEmpty() ? Set.of() : mapper.selectList(
                new LambdaQueryWrapper<PixivNovel>().in(PixivNovel::getSeriesId, seriesIds)
                        .eq(PixivNovel::getStatus, "IMPORTED").isNotNull(PixivNovel::getArchivePath))
                .stream().filter(novel -> novel.getArchivePath().contains("[pixiv-s" + novel.getSeriesId() + "]"))
                .map(PixivNovel::getSeriesId).collect(Collectors.toSet());
        return new ImportStatus(statuses, mergedSeriesIds);
    }

    public record ImportStatus(Map<Long, String> novels, Set<Long> mergedSeriesIds) { }

    /**
     * 分页查询已入库小说，可按标题、标签、作者及合集过滤。
     *
     * @param page    页码，从 1 开始，自动收敛
     * @param size    每页条数，自动收敛到 1~100
     * @param keyword 标题关键字，可为 {@code null}
     * @return 当前页小说列表
     */
    public List<PixivNovel> gallery(int page, int size, String keyword, String tag, String author, Long collectionId) {
        if ((keyword != null && keyword.length() > 200) || (tag != null && tag.length() > 64) ||
                (author != null && author.length() > 255) ||
                (collectionId != null && collectionId != -1 && collectionId <= 0))
            throw new IllegalArgumentException("画廊筛选条件无效");
        int safePage = Math.max(1, page), safeSize = Math.max(1, Math.min(size, 100));
        LambdaQueryWrapper<PixivNovel> query = new LambdaQueryWrapper<PixivNovel>()
                .eq(PixivNovel::getStatus, "IMPORTED").orderByDesc(PixivNovel::getUpdatedAt);
        if (keyword != null && !keyword.isBlank()) query.like(PixivNovel::getTitle, keyword.trim());
        if (tag != null && !tag.isBlank()) query.apply("JSON_CONTAINS(tags, JSON_QUOTE({0}))", tag.trim());
        if (author != null && !author.isBlank()) {
            String term = author.trim();
            query.and(group -> group.like(PixivNovel::getAuthorName, term).or().eq(PixivNovel::getAuthorId, term));
        }
        if (collectionId != null) {
            if (collectionId == -1) query.apply("NOT EXISTS (SELECT 1 FROM pixiv_collection_items i " +
                    "WHERE i.novel_id = pixiv_novels.novel_id)");
            else query.apply("EXISTS (SELECT 1 FROM pixiv_collection_items i " +
                    "WHERE i.novel_id = pixiv_novels.novel_id AND i.collection_id = {0})", collectionId);
        }
        return mapper.selectList(query.last("LIMIT " + safeSize + " OFFSET " + ((long) (safePage - 1) * safeSize)));
    }

    /**
     * 查询小说的导入事件，最新 100 条。
     *
     * @param novelId Pixiv 作品 ID
     * @return 导入事件列表，按 ID 倒序
     */
    public List<ImportEvent> events(long novelId) {
        return jdbc.query("SELECT status,message,created_at FROM pixiv_import_events WHERE novel_id=? " +
                "ORDER BY id DESC LIMIT 100", (rs, row) -> new ImportEvent(rs.getString("status"),
                rs.getString("message"), rs.getTimestamp("created_at").toLocalDateTime()), novelId);
    }

    private void event(long novelId, String status, String message) {
        jdbc.update("INSERT INTO pixiv_import_events(novel_id,status,message) VALUES (?,?,?)", novelId, status, message);
    }

    /**
     * 一条导入事件记录。
     *
     * @param status    事件对应的状态
     * @param message   事件说明
     * @param createdAt 发生时间
     */
    public record ImportEvent(String status, String message, java.time.LocalDateTime createdAt) { }

    /**
     * 标记小说进入抓取中状态，不存在则先建占位记录。
     *
     * @param novelId Pixiv 作品 ID
     */
    public void fetching(long novelId) {
        jdbc.update("INSERT INTO pixiv_novels (novel_id,title,status) VALUES (?,?,?) " +
                "ON DUPLICATE KEY UPDATE status = 'FETCHING', last_error = NULL", novelId, "Pixiv #" + novelId, "FETCHING");
        event(novelId, "FETCHING", "开始抓取小说");
    }

    /** Track a manual series request without replacing an existing readable copy. */
    public void seriesProgress(long novelId, long seriesId, String title, boolean failed) {
        if (failed) {
            recordImportFailure(novelId, seriesId, null, null, "系列导入失败");
        } else {
            jdbc.update("INSERT INTO pixiv_novels (novel_id,series_id,series_title,title,status) VALUES (?,?,?,?,'FETCHING') " +
                    "ON DUPLICATE KEY UPDATE status=IF(archive_path IS NULL,'FETCHING',status), " +
                    "series_id=IF(archive_path IS NULL,VALUES(series_id),series_id), " +
                    "last_error=IF(archive_path IS NULL,NULL,last_error)", novelId, seriesId, title, "Pixiv #" + novelId);
        }
    }

    /**
     * 保存抓取到的小说元数据，标签序列化为 JSON 后写入。
     *
     * @param novel       抓取结果
     * @param seriesTitle 所属系列标题，非系列作品为 {@code null}
     * @throws IllegalArgumentException 作品 ID 或标题非法、标签序列化失败时抛出
     */
    @Transactional
    public void save(PixivCrawlActivity.Novel novel, String seriesTitle) {
        saveMetadata(novel, seriesTitle, novel.content() == null ? 0 : novel.content().length());
    }

    /** Split imports release bodies after packaging each batch, before committing the entire series. */
    @Transactional
    public void saveMetadata(PixivCrawlActivity.Novel novel, String seriesTitle, int textLength) {
        if (novel.novelId() <= 0 || novel.title() == null) throw new IllegalArgumentException("小说元数据非法");
        String tags, details;
        var data = novel.details();
        var names = tagNames(novel);
        try {
            tags = json.writeValueAsString(names);
            details = data == null ? null : json.writeValueAsString(data);
        }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("标签内容非法", e); }
        jdbc.update("INSERT INTO pixiv_novels (novel_id,series_id,series_title,series_order,title,author_id,author_name,caption,tags,details,text_length,cover_url,status) " +
                        "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,'FETCHING') ON DUPLICATE KEY UPDATE series_id=VALUES(series_id), " +
                        "series_title=VALUES(series_title), series_order=VALUES(series_order), title=VALUES(title), " +
                        "author_id=VALUES(author_id), author_name=VALUES(author_name), caption=VALUES(caption), " +
                        "tags=VALUES(tags), details=COALESCE(VALUES(details),details), text_length=VALUES(text_length), cover_url=VALUES(cover_url), status='FETCHING', last_error=NULL",
                novel.novelId(), novel.seriesId(), seriesTitle == null && data != null ? data.seriesTitle() : seriesTitle,
                novel.seriesOrder(), novel.title(), novel.authorId(),
                novel.authorName(), novel.caption(), tags, details, textLength, novel.coverUrl());
        indexTags(novel, names);
        event(novel.novelId(), "FETCHING", "已获取正文与元数据");
    }

    /** Refresh the local index without touching the EPUB, collection, Komga ID or import workflow. */
    @Transactional
    public void refreshMetadata(PixivCrawlActivity.Novel novel) {
        var names = tagNames(novel);
        String tags, details;
        try {
            tags = names.isEmpty() ? null : json.writeValueAsString(names);
            details = novel.details() == null ? null : json.writeValueAsString(novel.details());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("作品元数据非法", e);
        }
        if (tags == null && details == null) throw new IllegalStateException("Pixiv 未返回可更新的数据");
        int updated = jdbc.update("UPDATE pixiv_novels SET tags=COALESCE(?,tags),details=COALESCE(?,details), " +
                        "cover_url=COALESCE(NULLIF(?,''),cover_url),updated_at=updated_at " +
                        "WHERE novel_id=? AND status='IMPORTED'", tags, details, novel.coverUrl(), novel.novelId());
        if (updated != 1) throw new IllegalStateException("作品导入状态已变化，请刷新后重试");
        if (tags != null) indexTags(novel, names);
    }

    private List<String> tagNames(PixivCrawlActivity.Novel novel) {
        return novel.tags() == null ? List.of() : novel.tags().stream()
                .filter(t -> t != null && !t.isBlank()).map(String::trim).distinct().toList();
    }

    private void indexTags(PixivCrawlActivity.Novel novel, List<String> names) {
        var data = novel.details();
        jdbc.update("DELETE FROM pixiv_novel_tags WHERE novel_id=?", novel.novelId());
        if (!names.isEmpty()) {
            var rows = names.stream().sorted().map(name -> new Object[]{name,
                    data == null || data.translations() == null ? null : data.translations().get(name)}).toList();
            jdbc.batchUpdate("INSERT INTO pixiv_tags(name,translation) VALUES(?,?) ON DUPLICATE KEY UPDATE " +
                    "translation=COALESCE(VALUES(translation),translation)", rows);
            jdbc.batchUpdate("INSERT INTO pixiv_novel_tags(novel_id,name) VALUES(?,?) ON DUPLICATE KEY UPDATE name=VALUES(name)",
                    names.stream().map(t -> new Object[]{novel.novelId(), t}).toList());
        }
    }

    /**
     * 批量更新小说的处理状态并记录事件。
     *
     * @param novels 小说列表
     * @param status 目标状态
     */
    public void status(List<PixivCrawlActivity.Novel> novels, String status) {
        for (PixivCrawlActivity.Novel novel : novels) {
            jdbc.update("UPDATE pixiv_novels SET status=? WHERE novel_id=?", status, novel.novelId());
            event(novel.novelId(), status, "PACKAGING".equals(status) ? "正在生成 EPUB" : "正在写入归档并等待 Komga 索引");
        }
    }

    /**
     * 批量标记小说为已入库，回填归档路径与 Komga 书目 ID，并同步订阅状态。
     *
     * @param novels 小说列表
     * @param path   EPUB 相对路径
     * @param bookId Komga 书目 ID
     */
    public void imported(List<PixivCrawlActivity.Novel> novels, String path, String bookId) {
        for (PixivCrawlActivity.Novel novel : novels) {
            jdbc.update("UPDATE pixiv_novels SET status='IMPORTED', archive_path=?, komga_book_id=?, last_error=NULL, " +
                            "retry_mode=NULL, retry_series_id=NULL, retry_collection_id=NULL WHERE novel_id=?",
                    path, bookId, novel.novelId());
            event(novel.novelId(), "IMPORTED", "已入库 Komga：" + bookId);
            subscriptionItems.statusByNovel(novel.novelId(), "IMPORTED");
        }
    }

    /**
     * 查询该系列所有已写入的合并版 EPUB 路径。
     *
     * @param seriesId 系列 ID
     * @return 归档路径列表，已去重
     */
    public List<String> mergedSeriesPaths(long seriesId) {
        return jdbc.queryForList("SELECT DISTINCT archive_path FROM pixiv_novels WHERE series_id=? " +
                "AND archive_path IS NOT NULL AND archive_path LIKE ?", String.class,
                seriesId, "%[pixiv-s" + seriesId + "]%.epub");
    }

    /** 拆分前记录旧合并本的实际章节，避免只凭系列总数判断是否可删除。 */
    public List<PixivNovel> mergedChapters(long seriesId) {
        return mapper.selectList(new LambdaQueryWrapper<PixivNovel>()
                .select(PixivNovel::getNovelId, PixivNovel::getArchivePath)
                .eq(PixivNovel::getSeriesId, seriesId)
                .apply("SUBSTRING_INDEX(archive_path, '/', -1) LIKE {0}", "[pixiv-s" + seriesId + "]%.epub")
                .orderByAsc(PixivNovel::getNovelId));
    }

    /**
     * 标记单本小说失败并记录错误信息，错误文本截断到 2000 字符。
     *
     * @param novelId Pixiv 作品 ID
     * @param error   错误信息，可为 {@code null}
     */
    public void failed(long novelId, String error) {
        recordImportFailure(novelId, null, null, null, error);
    }

    /** 只在失败状态落库时保存参数。历史活动没有完整参数，不能沿用上次失败的选择。 */
    @Transactional
    public void recordImportFailure(long novelId, Long seriesId, Long collectionId, String mode, String error) {
        String message = error == null ? "Unknown failure" : error.substring(0, Math.min(error.length(), 2000));
        // 系列更新失败时保留可阅读的旧归档，仅标记本次抓取的占位记录。
        int changed = jdbc.update("""
                UPDATE pixiv_novels SET status='FAILED', last_error=?, retry_mode=?, retry_series_id=?, retry_collection_id=?
                WHERE novel_id=? AND (? IS NULL OR (series_id=? AND archive_path IS NULL AND status='FETCHING'))
                """, message, mode, mode == null ? null : seriesId, collectionId, novelId, seriesId, seriesId);
        if (changed == 0) return;
        event(novelId, "FAILED", message);
        if (seriesId == null) subscriptionItems.statusByNovel(novelId, "FAILED");
    }

    /**
     * 标记整个系列在订阅侧为失败。
     *
     * @param seriesId 系列 ID
     */
    public void failedSeries(long seriesId) { subscriptionItems.statusBySeries(seriesId, "FAILED"); }
}
