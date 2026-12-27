package com.checker.service;

import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;

@Service
public class PixivIllustrationJobs {
    public record Request(String scope, boolean repair, List<String> keys, String previous, boolean deep) {
        public Request(String scope, boolean repair, List<String> keys, String previous) {
            this(scope,repair,keys,previous,false);
        }
    }
    public record Item(String key, String title, String status, int images, int missing, int chapters, String message) {}
    public record Batch(String id, boolean repair, int total, int done, int issues, int fixed, int failed,
                        int warnings, int matched, List<Item> items, boolean deep, String paused, boolean resumable, int cancelled, boolean stopping) {}

    private final JdbcTemplate jdbc;
    private final PixivIllustrationService service;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "pixiv-illustrations");
        thread.setDaemon(true);
        return thread;
    });

    public PixivIllustrationJobs(JdbcTemplate jdbc, PixivIllustrationService service) {
        this.jdbc = jdbc;
        this.service = service;
    }

    public String submit(Request request) {
        String id = UUID.randomUUID().toString();
        Map<String,Object> args = new HashMap<>();
        args.put("batch", id);
        args.put("repair", request.repair());
        args.put("deep", request.deep());
        String filter = switch (Objects.toString(request.scope(), "")) {
            case "ALL" -> "";
            case "SELECTED" -> {
                if (request.keys() == null || request.keys().isEmpty() || request.keys().size() > 200 ||
                        request.keys().stream().anyMatch(k -> k == null || k.isBlank() || k.length() > 140))
                    throw new IllegalArgumentException("请先选择书籍，单次最多 200 本");
                args.put("keys", request.keys());
                yield " AND n.book_key IN (:keys)";
            }
            case "ISSUES" -> {
                if (!request.repair() || request.previous() == null) throw new IllegalArgumentException("请先检查插图");
                Integer deep = jdbc.queryForObject("SELECT MAX(deep_check+0) FROM pixiv_illustration_items WHERE batch_id=?",
                        Integer.class, request.previous());
                if (deep == null) throw new IllegalArgumentException("检查批次不存在");
                args.put("deep", deep == 1);
                args.put("previous", request.previous());
                yield " AND n.book_key IN (SELECT book_key FROM pixiv_illustration_items WHERE batch_id=:previous AND status='MISSING')";
            }
            default -> throw new IllegalArgumentException("请选择检查范围");
        };
        return jdbc.execute((ConnectionCallback<String>) conn -> {
            if (!lock(conn, "pixiv_illustration_submit")) throw new IllegalStateException("请稍后再试");
            try {
                if (pending()) throw new IllegalStateException("已有插图任务正在运行，请等待完成");
                int inserted = new NamedParameterJdbcTemplate(jdbc).update("""
                        INSERT INTO pixiv_illustration_items(batch_id,repair,deep_check,book_key,title)
                        SELECT :batch,:repair,:deep,n.book_key,IF(COUNT(*)>1,COALESCE(MAX(n.series_title),MIN(n.title)),MIN(n.title))
                        FROM pixiv_novels n WHERE n.status='IMPORTED'
                        """ + filter + " GROUP BY n.book_key ORDER BY MIN(n.novel_id)", args);
                if (inserted == 0) throw new IllegalArgumentException("没有符合条件的已入库书籍");
                return id;
            } finally { unlock(conn, "pixiv_illustration_submit"); }
        });
    }

    public Batch report(String batch, int page, boolean problems) {
        if (page < 1) throw new IllegalArgumentException("页码无效");
        if (batch == null || batch.isBlank()) {
            var ids = jdbc.queryForList("SELECT batch_id FROM pixiv_illustration_items ORDER BY id DESC LIMIT 1", String.class);
            if (ids.isEmpty()) return null;
            batch = ids.get(0);
        }
        String where = " FROM pixiv_illustration_items WHERE batch_id=?";
        var counts = jdbc.queryForMap("""
                SELECT COUNT(*) total,MAX(repair+0) repair, MAX(deep_check+0) deep,
                SUM(status IN ('PENDING','RUNNING','COOLDOWN','PAUSED')) pending,
                MAX(IF(status IN ('COOLDOWN','PAUSED'),message,'')) pause_message,
                SUM(status='PAUSED') resumable, SUM(status='CANCELLED') cancelled, SUM(status='RUNNING' AND cancel_requested) stopping,
                SUM(status='MISSING') issues,SUM(status='FIXED') fixed,SUM(status='ERROR') failed,
                SUM(status='WARNING') warnings
                """ + where, batch);
        int total = number(counts, "total");
        if (total == 0) throw new IllegalArgumentException("插图任务不存在");
        int issues = number(counts,"issues"), failed = number(counts,"failed"), warnings = number(counts,"warnings");
        if (problems) where += " AND status IN ('MISSING','ERROR','WARNING')";
        var list = jdbc.query("SELECT *" + where + " ORDER BY id LIMIT 20 OFFSET ?", (r, n) ->
                new Item(r.getString("book_key"), r.getString("title"), r.getString("status"), r.getInt("images"),
                        r.getInt("missing"), r.getInt("chapters"), r.getString("message")), batch, (page - 1L) * 20);
        return new Batch(batch, number(counts,"repair") != 0, total, total - number(counts,"pending"), issues,
                number(counts,"fixed"), failed, warnings, problems ? issues + failed + warnings : total, list,
                number(counts,"deep") > 0, (String) counts.get("pause_message"), number(counts,"resumable") > 0, number(counts,"cancelled"), number(counts,"stopping") > 0);
    }

    private static int number(Map<String,Object> map, String field) { return ((Number) map.get(field)).intValue(); }

    public void control(String batch, String action) {
        switch (action) {
            case "resume" -> jdbc.update("""
                    UPDATE pixiv_illustration_items SET status='PENDING',message='',resume_at=NULL
                    WHERE batch_id=? AND status='PAUSED' AND deep_check=1
                    """, batch);
            case "stop" -> jdbc.update("""
                    UPDATE pixiv_illustration_items SET cancel_requested=1,
                    message=IF(status='RUNNING','正在停止','已停止'),status=IF(status='RUNNING','RUNNING','CANCELLED')
                    WHERE batch_id=? AND deep_check=1 AND status IN ('PENDING','RUNNING','COOLDOWN','PAUSED')
                    """, batch);
            default -> throw new IllegalArgumentException("无效的任务操作");
        }
    }

    private boolean pending() {
        return !jdbc.queryForList("SELECT id FROM pixiv_illustration_items WHERE status IN ('PENDING','RUNNING','COOLDOWN','PAUSED') LIMIT 1",
                Long.class).isEmpty();
    }

    @PostConstruct
    void start() {
        // Keep queue progress independent from the subscription scheduler's network waits.
        executor.scheduleWithFixedDelay(() -> {
            try { if (pending()) drain(); }
            catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("插图检查队列等待重试", e);
            }
        }, 3, 3, TimeUnit.SECONDS);
    }

    // MySQL releases this session lock if the service stops. A replacement resumes unfinished books.
    void drain() {
        jdbc.execute((ConnectionCallback<Void>) conn -> {
            if (!lock(conn, "pixiv_illustration_worker")) return null;
            try {
                while (!Thread.currentThread().isInterrupted() && conn.isValid(3)) {
                    var rows = jdbc.queryForList("""
                            SELECT id,batch_id,book_key,repair+0 repair,deep_check+0 deep,status,
                            IF(resume_at > NOW(3),1,0) waiting FROM pixiv_illustration_items
                            WHERE status IN ('PENDING','RUNNING','COOLDOWN','PAUSED') ORDER BY id LIMIT 1
                            """);
                    if (rows.isEmpty()) break;
                    var row = rows.get(0);
                    Object id = row.get("id");
                    if ("PAUSED".equals(row.get("status")) || number(row,"waiting") == 1) break;
                    if (jdbc.update("""
                            UPDATE pixiv_illustration_items SET status='RUNNING',message='',resume_at=NULL
                            WHERE id=? AND status<>'CANCELLED'
                            """, id) == 0) continue;
                    boolean deep = number(row,"deep") != 0;
                    Runnable checkpoint = () -> {
                        if (Thread.currentThread().isInterrupted() || (deep && Boolean.TRUE.equals(jdbc.queryForObject(
                                "SELECT cancel_requested FROM pixiv_illustration_items WHERE id=?", Boolean.class,id))))
                            throw new CancellationException();
                    };
                    var result = service.process((String) row.get("book_key"), number(row,"repair") != 0,
                            deep ? (String)row.get("batch_id") : null, checkpoint);
                    if (Thread.currentThread().isInterrupted()) break;
                    jdbc.update("""
                            UPDATE pixiv_illustration_items SET
                              status=IF(cancel_requested AND ? IN ('COOLDOWN','PAUSED'),'CANCELLED',?),
                              images=?,missing=?,chapters=?,message=?,
                              resume_at=IF(?='COOLDOWN',DATE_ADD(NOW(3), INTERVAL 30 MINUTE),NULL) WHERE id=?
                            """, result.status(), result.status(), result.images(), result.missing(), result.chapters(),
                            result.message(),result.status(),id);
                }
            } finally { unlock(conn, "pixiv_illustration_worker"); }
            return null;
        });
    }

    private static boolean lock(Connection conn, String name) throws SQLException {
        try (var stmt = conn.prepareStatement("SELECT GET_LOCK(?,0)")) {
            stmt.setString(1, name);
            try (var rs = stmt.executeQuery()) { return rs.next() && rs.getInt(1) == 1; }
        }
    }

    private static void unlock(Connection conn, String name) throws SQLException {
        try (var stmt = conn.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            stmt.setString(1, name);
            stmt.execute();
        }
    }

    @PreDestroy public void stop() { executor.shutdownNow(); }
}
