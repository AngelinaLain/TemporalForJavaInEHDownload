package com.checker.service;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.SearchOptions;
import com.checker.manager.collection.PixivCollectionManager;
import com.checker.model.dataobject.PixivNovel;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class PixivShelfService {
    private final NamedParameterJdbcTemplate db;
    private final PixivNovelLinks links;
    private final PixivCollectionManager collections;

    public PixivShelfService(JdbcTemplate jdbc, PixivNovelLinks links, PixivCollectionManager collections) {
        this.db = new NamedParameterJdbcTemplate(jdbc);
        this.links = links;
        this.collections = collections;
    }

    public record Query(int page, int size, String keyword, String field, String author, Long collectionId,
                        List<String> tags, SearchOptions options, boolean showBlocked, String sort) { }
    public record Book(String key, List<PixivNovel> chapters) { }
    public record Shelf(long total, List<Book> books) { }
    public record Tag(String name, String translation, String alias, boolean favorite, boolean blocked, long count) { }

    private static String clean(String value, int limit) {
        String term = value == null ? "" : value.trim();
        if (term.length() > limit) throw new IllegalArgumentException("检索条件过长");
        return term;
    }

    private static final String TAG_JOIN = " FROM pixiv_novel_tags nt JOIN pixiv_tags t ON t.name=nt.name ";
    private static String tagCondition(String arg) {
        return "EXISTS (SELECT 1" + TAG_JOIN + "WHERE nt.novel_id=n.novel_id AND " +
                "(t.name=:" + arg + " OR t.alias=:" + arg + " OR t.translation=:" + arg + "))";
    }

    /** Match all criteria on a single chapter, paginate book keys, then hydrate complete books. */
    @Transactional(readOnly = true)
    public Shelf find(Query q) {
        int size = q.size() <= 0 ? 20 : Math.min(50, q.size());
        var params = new MapSqlParameterSource("limit", size)
                .addValue("skip", (long) (Math.max(1, q.page()) - 1) * size);
        StringBuilder where = new StringBuilder("n.status='IMPORTED'");
        String keyword = clean(q.keyword(), 200);
        if (!keyword.isEmpty()) {
            params.addValue("q", keyword);
            String title = "LOCATE(:q,n.title)>0 OR LOCATE(:q,n.series_title)>0";
            String summary = "LOCATE(:q,n.caption)>0";
            where.append(" AND (").append(switch (Objects.toString(q.field(), "")) {
                case "title" -> title;
                case "caption" -> summary;
                case "id" -> "CAST(n.novel_id AS CHAR)=:q OR CAST(n.series_id AS CHAR)=:q";
                default -> title + " OR " + summary;
            }).append(")");
        }
        if (!clean(q.author(), 255).isEmpty()) {
            params.addValue("author", q.author().trim());
            where.append(" AND (n.author_id=:author OR LOCATE(:author,n.author_name)>0)");
        }
        if (q.collectionId() != null) {
            boolean none = q.collectionId() == -1;
            if (!none && q.collectionId() <= 0) throw new IllegalArgumentException("合集无效");
            where.append(none ? " AND NOT" : " AND").append(" EXISTS (SELECT 1 FROM pixiv_collection_items ci " +
                    "WHERE ci.novel_id=n.novel_id").append(none ? ")" : " AND ci.collection_id=:collection)");
            params.addValue("collection", q.collectionId());
        }
        SearchOptions opt = q.options() == null ? new SearchOptions(false, List.of(), null, null, null, "") : q.options().checked();
        if (q.tags() != null && !q.tags().isEmpty()) {
            if (q.tags().size() > 10) throw new IllegalArgumentException("最多选择 10 个标签");
            StringJoiner group = new StringJoiner(opt.anyTag() ? " OR " : " AND ", " AND (", ")");
            for (int i = 0; i < q.tags().size(); i++) {
                String key = "tag" + i;
                params.addValue(key, clean(q.tags().get(i), 255));
                group.add(tagCondition(key));
            }
            where.append(group);
        }
        // Exclusions hide the whole merged book, including when a different chapter matched.
        if (!q.showBlocked() || !opt.excludeTags().isEmpty()) {
            where.append(" AND NOT EXISTS (SELECT 1").append(TAG_JOIN)
                    .append("JOIN pixiv_novels x ON x.novel_id=nt.novel_id WHERE x.book_key=n.book_key ")
                    .append("AND x.status='IMPORTED' AND (").append(q.showBlocked() ? "FALSE" : "t.blocked=1");
            if (!opt.excludeTags().isEmpty()) {
                params.addValue("excluded", opt.excludeTags());
                where.append(" OR t.name IN (:excluded) OR t.alias IN (:excluded) OR t.translation IN (:excluded)");
            }
            where.append("))");
        }
        if ("series".equals(opt.kind())) where.append(" AND n.series_id IS NOT NULL");
        if ("single".equals(opt.kind())) where.append(" AND n.series_id IS NULL");
        if (opt.minLength() != null) {
            params.addValue("lo", opt.minLength());
            where.append(" AND n.text_length>=:lo");
        }
        if (opt.maxLength() != null) {
            params.addValue("hi", opt.maxLength());
            where.append(" AND n.text_length<=:hi");
        }
        String bookmarks = "CAST(JSON_UNQUOTE(JSON_EXTRACT(n.details,'$.bookmark_count')) AS UNSIGNED)";
        if (opt.minBookmarks() != null) {
            params.addValue("minFav", opt.minBookmarks());
            where.append(" AND ").append(bookmarks).append(">=:minFav");
        }
        String sort = switch (Objects.toString(q.sort(), "")) {
            case "earliest" -> "MIN(n.updated_at) ASC";
            case "length" -> "SUM(n.text_length) DESC";
            case "bookmarks" -> "MAX(" + bookmarks + ") DESC";
            default -> "MAX(n.updated_at) DESC";
        };
        String from = " FROM pixiv_novels n WHERE " + where;
        long count = db.queryForObject("SELECT COUNT(DISTINCT n.book_key)" + from, params, Long.class);
        if (count == 0) return new Shelf(0, List.of());
        String sql = "WITH hits AS (SELECT n.book_key,n.novel_id,n.text_length,n.updated_at,n.details" + from +
                "), page_keys AS (SELECT n.book_key,ROW_NUMBER() OVER(ORDER BY " + sort + ",n.book_key) AS pos " +
                "FROM hits n GROUP BY n.book_key ORDER BY pos LIMIT :limit OFFSET :skip) " +
                "SELECT n.*, (h.novel_id IS NOT NULL) AS matched FROM page_keys p " +
                "JOIN pixiv_novels n ON n.book_key=p.book_key LEFT JOIN hits h ON h.novel_id=n.novel_id " +
                "WHERE n.status='IMPORTED' ORDER BY p.pos,n.series_order,n.novel_id";
        var mapper = BeanPropertyRowMapper.newInstance(PixivNovel.class);
        Map<String,List<PixivNovel>> groups = new LinkedHashMap<>();
        List<PixivNovel> rows = db.query(sql, params, (rs, i) -> {
            var novel = mapper.mapRow(rs, i);
            groups.computeIfAbsent(rs.getString("book_key"), k -> new ArrayList<>()).add(novel);
            return novel;
        });
        var names = collections.memberships(rows.stream().map(PixivNovel::getNovelId).toList());
        for (var row : links.addAll(rows)) row.setCollectionNames(names.getOrDefault(row.getNovelId(), List.of()));
        return new Shelf(count, groups.entrySet().stream().map(e -> new Book(e.getKey(), e.getValue())).toList());
    }

    public List<Tag> tags(String term, String related, String scope, int page, int size) {
        int limit = Math.max(1, Math.min(200, size));
        String condition = switch (scope) {
            case "favorite" -> " AND t.favorite=1";
            case "blocked" -> " AND t.blocked=1";
            default -> "";
        };
        if (!clean(related, 255).isEmpty()) condition += " AND t.name<>:related AND EXISTS " +
                "(SELECT 1 FROM pixiv_novel_tags r WHERE r.novel_id=nt.novel_id AND r.name=:related)";
        return db.query("SELECT t.*,COUNT(DISTINCT n.book_key) AS books" + TAG_JOIN +
                "JOIN pixiv_novels n ON nt.novel_id=n.novel_id WHERE n.status='IMPORTED' " +
                "AND (LOCATE(:term,t.name)>0 OR LOCATE(:term,t.translation)>0 OR LOCATE(:term,t.alias)>0)" +
                condition + " GROUP BY t.name ORDER BY t.favorite DESC,books DESC,t.name LIMIT :limit OFFSET :skip",
                Map.of("term", clean(term, 255), "related", clean(related, 255), "limit", limit,
                        "skip", (long) (Math.max(1, page)-1)*limit),
                (r,i) -> new Tag(r.getString("name"), r.getString("translation"), r.getString("alias"),
                        r.getBoolean("favorite"), r.getBoolean("blocked"), r.getLong("books")));
    }

    public void update(Tag tag) {
        db.update("UPDATE pixiv_tags SET alias=NULLIF(:alias,''),favorite=:favorite,blocked=:blocked WHERE name=:name",
                Map.of("alias", clean(tag.alias(),128), "favorite",tag.favorite(),
                        "blocked",tag.blocked(), "name",clean(tag.name(),255)));
    }
}
