package com.checker.dao.rss;

import com.checker.config.rss.RssConfig;
import com.checker.model.dto.rss.RssSubscriptionRequest;
import com.checker.search.EhSearchQueryBuilder;
import com.checker.dto.RssSearchItem;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.sql.ResultSetMetaData;
import java.util.*;

/**
 * RSS 订阅的持久化收件箱与事务性发件箱，负责订阅快照、抓取进度游标和下载任务的落库。
 *
 * <p>所有写入均在事务模板内完成；事务内不发起任何网络调用。</p>
 */
@Repository
public class RssStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final RssConfig config;
    /**
     * 注入数据库访问、JSON 序列化、事务模板与 RSS 配置。
     *
     * @param db      数据库访问模板
     * @param json    JSON 序列化工具，用于保存订阅条件快照
     * @param manager 事务管理器
     * @param config  RSS 抓取与批次参数
     */
    public RssStore(JdbcTemplate db, ObjectMapper json, PlatformTransactionManager manager, RssConfig config) {
        this.db = db; this.json = json; this.tx = new TransactionTemplate(manager); this.config = config;
    }
    /**
     * 订阅在某一修订版本下的抓取进度快照。
     *
     * @param id          订阅主键
     * @param revision    订阅修订号，条件变更后递增
     * @param request     订阅条件
     * @param baseline    基线时间戳（毫秒），早于该时间的条目只作为历史基线
     * @param coverage    已连续覆盖到的时间戳（毫秒），为空表示尚未回填完成
     * @param cursor      回填扫描游标，为空表示从最新一页开始
     * @param scanStarted 本轮回填开始时间（毫秒），为空表示当前没有进行中的回填
     * @param scanBefore  本轮回填的时间下界（毫秒）
     * @param scanPages   本轮回填已扫描页数
     * @param lastBackfill 最近一次回填完成时间（毫秒）
     * @param lastSuccess 最近一次抓取成功时间（毫秒）
     */
    public record Snapshot(String id, int revision, RssSubscriptionRequest request, long baseline,
                           Long coverage, String cursor, Long scanStarted, Long scanBefore, int scanPages, Long lastBackfill, Long lastSuccess) {}
    /**
     * 一批待下载任务的分发信息。
     *
     * @param id         批次主键
     * @param workflowId 工作流标识
     * @param runId      运行标识，尚未启动时为空
     * @param status     批次状态
     * @param createdAt  创建时间（毫秒）
     * @param urls       本批次包含的下载地址
     */
    public record Batch(String id, String workflowId, String runId, String status, long createdAt, List<String> urls) {}
    /**
     * 单条下载任务的当前状态。
     *
     * @param gid      画廊 GID
     * @param attempts 已尝试次数
     * @param status   任务状态
     */
    public record Task(long gid, int attempts, String status) {}

    static final RowMapper<Map<String, Object>> ROW = (rs, n) -> {
        Map<String, Object> map = new LinkedHashMap<>();
        ResultSetMetaData meta = rs.getMetaData();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            String label = meta.getColumnLabel(i).toLowerCase(Locale.ROOT);
            StringBuilder camel = new StringBuilder(); boolean upper = false;
            for (char c : label.toCharArray()) {
                if (c == '_') upper = true;
                else { camel.append(upper ? Character.toUpperCase(c) : c); upper = false; }
            }
            map.put(camel.toString(), rs.getObject(i));
        }
        return map;
    };
    private String encode(Object value) {
        try { return json.writeValueAsString(value); } catch (Exception e) { throw new IllegalArgumentException("订阅条件无法保存", e); }
    }
    private RssSubscriptionRequest decode(String value) {
        try { return json.readValue(value, RssSubscriptionRequest.class); } catch (Exception e) { throw new IllegalStateException("订阅条件损坏", e); }
    }
    /**
     * 列出全部未删除的订阅，并附带条件快照、路由、合集归位统计与条目状态汇总。
     *
     * @return 订阅视图列表，按创建时间倒序
     */
    public List<Map<String, Object>> list() {
        var rows = db.query("SELECT s.*,c.name collection_name FROM rss_subscription s LEFT JOIN eh_gallery_collections c ON c.id=s.collection_id WHERE s.deleted=FALSE ORDER BY s.created_at DESC", ROW);
        for (var row : rows) {
            var request = decode((String) row.remove("configJson"));
            row.put("config", request);
            row.put("name", request.getName());
            row.put("route", EhSearchQueryBuilder.rssRoute(request.getSearchOptions()));
            row.put("collectionCounts", db.query("SELECT t.status,COUNT(*) total FROM rss_collection_task t WHERE t.subscription_id=? AND t.collection_id=? AND t.revision=? GROUP BY t.status", ROW, row.get("id"), row.get("collectionId"), row.get("revision")));
            // 匹配已有画廊的数量：归合集时优先归位既有画廊，而不是重复版本。
            row.put("matched", db.queryForObject("SELECT COUNT(*) FROM rss_item i JOIN eh_galleries g ON g.gid=i.gid WHERE i.subscription_id=? AND i.revision=? AND g.duplicate_of_gid IS NOT NULL", Long.class, row.get("id"), row.get("revision")));
            row.put("counts", db.query("SELECT COALESCE(t.status,CASE WHEN i.eligible=TRUE THEN 'COLLECTED' ELSE 'BASELINE' END) status,COUNT(*) total FROM rss_item i LEFT JOIN rss_download_task t ON t.gid=i.gid WHERE i.subscription_id=? AND i.revision=? GROUP BY COALESCE(t.status,CASE WHEN i.eligible=TRUE THEN 'COLLECTED' ELSE 'BASELINE' END)", ROW, row.get("id"), row.get("revision")));
        }
        return rows;
    }
    /**
     * 新增或更新订阅；检索条件变化时递增修订号并重置抓取基线，避免旧工作流覆盖新条件。
     *
     * @param id      订阅主键，为空表示新建
     * @param request 订阅条件，保存前会做合法性校验
     * @return 订阅主键，新建时为新生成的 UUID
     * @throws IllegalArgumentException 订阅条件不合法、订阅不存在或所选合集不存在时抛出
     */
    public String save(String id, RssSubscriptionRequest request) {
        request.validate();
        String key = id == null ? UUID.randomUUID().toString() : id;
        tx.executeWithoutResult(status -> {
            long now = System.currentTimeMillis();
            long baseline = (now / 60000) * 60000 - (request.getInitialMode().equals("CURRENT") ? request.getHistoryDays() * 86400000L : 0);
            if (id == null) {
                db.update("INSERT INTO rss_subscription(id,config_json,enabled,auto_download,baseline_at,next_poll_at,created_at) VALUES(?,?,?,?,?,?,?)", key, encode(request), request.isEnabled(), request.isAutoDownload(), baseline, now, now);
            } else {
                var rows = db.query("SELECT * FROM rss_subscription WHERE id=? AND deleted=FALSE FOR UPDATE", ROW, id);
                if (rows.isEmpty()) throw new IllegalArgumentException("订阅不存在");
                RssSubscriptionRequest previous = decode((String) rows.get(0).get("configJson"));
                boolean changed = !EhSearchQueryBuilder.query(previous.getSearchOptions()).equals(EhSearchQueryBuilder.query(request.getSearchOptions()))
                        || !previous.getInitialMode().equals(request.getInitialMode()) || previous.getHistoryDays() != request.getHistoryDays();
                db.update("UPDATE rss_subscription SET config_json=?,enabled=?,auto_download=?,next_poll_at=? WHERE id=?", encode(request), request.isEnabled(), request.isAutoDownload(), now, id);
                if (changed) db.update("UPDATE rss_subscription SET revision=revision+1,baseline_at=?,coverage_at=NULL,last_backfill_at=NULL,scan_cursor=NULL,scan_started_at=NULL,scan_before_at=NULL,scan_pages=0,last_error=NULL,error_count=0 WHERE id=?", baseline, id);
            }
            // 保持RSS分配使用的收集前订阅锁顺序。
            if (request.isCollectionEnabled()) {
                var names = db.queryForList("SELECT name FROM eh_gallery_collections WHERE id=? FOR UPDATE", String.class, request.getCollectionId());
                if (names.isEmpty()) throw new IllegalArgumentException("所选画廊合集已不存在，请重新选择或新建");
                com.checker.manager.collection.GallerySeriesPlacementService.safeDirectory(names.get(0));
            }
            db.update("UPDATE rss_subscription SET collection_enabled=?,collection_id=? WHERE id=?", request.isCollectionEnabled(), request.getCollectionId(), key);
            db.update("INSERT IGNORE INTO rss_subscription_revision(subscription_id,revision,config_json,baseline_at) SELECT id,revision,config_json,baseline_at FROM rss_subscription WHERE id=?",key);
        });
        return key;
    }
    /**
     * 启用或停用订阅，并立即重置下次抓取时间。
     *
     * @param id      订阅主键
     * @param enabled 是否启用
     */
    public void enable(String id, boolean enabled) {
        require(id);
        db.update("UPDATE rss_subscription SET enabled=?,next_poll_at=? WHERE id=?", enabled, System.currentTimeMillis(), id);
    }
    /**
     * 逻辑删除订阅并同时停用，保留历史条目供追溯。
     *
     * @param id 订阅主键
     */
    public void delete(String id) { require(id); db.update("UPDATE rss_subscription SET deleted=TRUE,enabled=FALSE WHERE id=?", id); }

    /**
     * 请求立即抓取一次，仅对已启用的订阅生效。
     *
     * @param id 订阅主键
     */
    public void requestPoll(String id) { require(id); db.update("UPDATE rss_subscription SET next_poll_at=0,last_backfill_at=NULL WHERE id=? AND enabled=TRUE", id); }
    private void require(String id) {
        if (db.queryForObject("SELECT COUNT(*) FROM rss_subscription WHERE id=? AND deleted=FALSE", Long.class, id) == 0) throw new IllegalArgumentException("订阅不存在");
    }
    /**
     * 查询已到抓取时间且仍启用的订阅，单次最多返回 30 条。
     *
     * @return 待抓取订阅的 ID 与修订号
     */
    public List<Map<String,Object>> due() {
        return db.query("SELECT id,revision FROM rss_subscription WHERE enabled=TRUE AND deleted=FALSE AND next_poll_at<=? ORDER BY next_poll_at LIMIT 30", ROW, System.currentTimeMillis());
    }
    /**
     * 按 ID 与修订号读取可抓取的订阅快照。
     *
     * @param id       订阅主键
     * @param revision 订阅修订号
     * @return 订阅快照；订阅不存在、已停用或已删除时返回 {@code null}
     */
    public Snapshot load(String id, int revision) {
        var rows = db.query("SELECT * FROM rss_subscription WHERE id=? AND revision=? AND enabled=TRUE AND deleted=FALSE", ROW, id, revision);
        if (rows.isEmpty()) return null;
        var r = rows.get(0);
        return new Snapshot(id, revision, decode((String) r.get("configJson")), number(r,"baselineAt"), nullable(r,"coverageAt"), (String) r.get("scanCursor"), nullable(r,"scanStartedAt"), nullable(r,"scanBeforeAt"), (int) number(r,"scanPages"), nullable(r,"lastBackfillAt"), nullable(r,"lastSuccessAt"));
    }
    private static long number(Map<String,Object> row,String key) { return ((Number) row.get(key)).longValue(); }
    private static Long nullable(Map<String,Object> row,String key) { return row.get(key) == null ? null : number(row,key); }
    /**
     * 登记一次抓取运行记录，已存在同 ID 记录时忽略。
     *
     * @param run 运行标识
     * @param s   本次运行对应的订阅快照
     */
    public void beginRun(String run, Snapshot s) {
        db.update("INSERT IGNORE INTO rss_poll_run(id,subscription_id,revision,started_at,status) VALUES(?,?,?,?, 'RUNNING')", run, s.id(), s.revision(), System.currentTimeMillis());
    }
    /**
     * 在事务内写入本轮抓到的条目，先锁定订阅并确认修订号未变化。
     *
     * @param s     抓取开始时的订阅快照
     * @param items 本轮解析出的条目
     * @return 实际新写入的条目数量；订阅已被修改或停用时返回 0
     */
    public int record(Snapshot s, List<RssSearchItem> items) {
        return tx.execute(status -> {
            // L锁定并重新检查修订，以便旧工作流不能覆盖新编辑的订阅。
            var current = db.query("SELECT revision,enabled,deleted FROM rss_subscription WHERE id=? FOR UPDATE", ROW, s.id());
            if (current.isEmpty() || number(current.get(0),"revision") != s.revision() || !Boolean.TRUE.equals(current.get(0).get("enabled")) || Boolean.TRUE.equals(current.get(0).get("deleted"))) return 0;
            int inserted = 0; long now = System.currentTimeMillis();
            for (RssSearchItem item : items) {
                boolean eligible = item.publishedAt() >= s.baseline();
                inserted += db.update("INSERT IGNORE INTO rss_item(subscription_id,revision,gid,token,url,title,published_at,discovered_at,eligible) VALUES(?,?,?,?,?,?,?,?,?)", s.id(),s.revision(),item.gid(),item.token(),item.url(),item.title(),item.publishedAt(),now,eligible);
            }
            return inserted;
        });
    }
    /**
     * 开始或继续历史回填扫描，写入本次扫描的时间下界并重置游标。
     *
     * @param s 当前订阅快照
     * @return 重新读取后的订阅快照
     */
    public Snapshot beginScan(Snapshot s) {
        long now = System.currentTimeMillis();
        long before = s.coverage() == null ? s.baseline() : Math.max(s.baseline(), s.coverage() - 3600000L);
        db.update("UPDATE rss_subscription SET scan_started_at=?,scan_before_at=?,scan_cursor=NULL,scan_pages=0 WHERE id=? AND revision=? AND scan_started_at IS NULL AND enabled=TRUE AND deleted=FALSE", now,before,s.id(),s.revision());
        return load(s.id(),s.revision());
    }
    /**
     * 保存回填进度：完成时把扫描起点提升为已覆盖时间，未完成时记录游标与已扫描页数。
     *
     * @param s        当前订阅快照
     * @param next     下一页游标
     * @param complete 本轮回填是否已完成
     * @param pages    已扫描页数
     */
    public void checkpoint(Snapshot s, String next, boolean complete, int pages) {
        if (complete) {
            db.update("UPDATE rss_subscription SET coverage_at=scan_started_at,last_backfill_at=?,scan_started_at=NULL,scan_before_at=NULL,scan_cursor=NULL,scan_pages=0 WHERE id=? AND revision=? AND scan_started_at=?", System.currentTimeMillis(), s.id(),s.revision(),s.scanStarted());
        } else {
            db.update("UPDATE rss_subscription SET scan_cursor=?,scan_pages=? WHERE id=? AND revision=? AND scan_started_at=? AND scan_pages<=?",next,pages,s.id(),s.revision(),s.scanStarted(),pages);
        }
    }
    /**
     * 结束一次抓取运行，并按成功或失败更新下次抓取时间与错误信息。
     *
     * @param run   运行标识
     * @param s     订阅快照
     * @param count 本轮新写入的条目数量
     * @param pages 本轮抓取的页数
     * @param error 失败原因，为空表示本次运行成功
     */
    public void finish(String run, Snapshot s, int count, int pages, String error) {
        tx.executeWithoutResult(status -> {
            long now = System.currentTimeMillis();
            int finished=db.update("UPDATE rss_poll_run SET finished_at=?,status=?,discovered_count=?,pages=?,message=? WHERE id=? AND finished_at IS NULL",now,error == null ? "SUCCESS" : "ERROR",count,pages,shortError(error),run);
            if (finished==0) return;
            if (error == null) db.update("UPDATE rss_subscription SET next_poll_at=?,last_success_at=?,last_error=NULL,error_count=0 WHERE id=? AND revision=?",now+s.request().getIntervalMinutes()*60000L,now,s.id(),s.revision());
            else db.update("UPDATE rss_subscription SET next_poll_at=?,last_error=?,error_count=error_count+1 WHERE id=? AND revision=?",now+Math.max(5,s.request().getIntervalMinutes())*60000L,shortError(error),s.id(),s.revision());
        });
    }
    static String shortError(String error) { return error == null ? null : error.substring(0, Math.min(1900,error.length())); }

    /**
     * 分页查询订阅下的条目，附带下载、去重与合集归位状态。
     *
     * @param id   订阅主键
     * @param page 页码，从 1 开始
     * @param size 每页数量，取值 1-100
     * @return 包含条目列表 records 与总数 total 的结果
     */
    public Map<String,Object> items(String id, int page, int size) {
        require(id); int limit = Math.max(1,Math.min(100,size)); int offset = (Math.max(1,page)-1)*limit;
        var rows = db.query("SELECT i.*,r.config_json condition_snapshot,COALESCE(t.status,CASE WHEN i.eligible=TRUE THEN 'COLLECTED' ELSE 'BASELINE' END) status,t.attempts,COALESCE(t.last_error,b.last_error) last_error,b.workflow_id,g.download_status,g.duplicate_of_gid,ct.status collection_status,ct.last_error collection_error FROM rss_item i JOIN rss_subscription s ON s.id=i.subscription_id LEFT JOIN rss_subscription_revision r ON r.subscription_id=i.subscription_id AND r.revision=i.revision LEFT JOIN rss_download_task t ON i.gid=t.gid LEFT JOIN rss_batch b ON t.batch_id=b.id LEFT JOIN eh_galleries g ON g.gid=i.gid LEFT JOIN rss_collection_task ct ON ct.subscription_id=i.subscription_id AND ct.gid=i.gid AND ct.collection_id=s.collection_id AND ct.revision=i.revision AND s.collection_enabled=TRUE AND i.revision=s.revision WHERE i.subscription_id=? ORDER BY i.discovered_at DESC,i.gid DESC LIMIT ? OFFSET ?",ROW,id,limit,offset);
        for (var row:rows) {
            String snapshot=(String)row.remove("conditionSnapshot");
            row.put("searchQuery",snapshot==null ? "" : decode(snapshot).getSearchOptions().getKeyword());
        }
        return Map.of("records",rows,"total",db.queryForObject("SELECT COUNT(*) FROM rss_item WHERE subscription_id=?",Long.class,id));
    }
    /**
     * 查询订阅最近 100 次抓取运行记录。
     *
     * @param id 订阅主键
     * @return 抓取运行记录，按开始时间倒序
     */
    public List<Map<String,Object>> runs(String id) { require(id); return db.query("SELECT * FROM rss_poll_run WHERE subscription_id=? ORDER BY started_at DESC LIMIT 100",ROW,id); }

    /**
     * 把已启用自动下载的订阅条目登记为待下载任务，已存在的任务保持不变。
     */
    public void enqueue() {
        long now = System.currentTimeMillis();
        db.update("INSERT IGNORE INTO rss_download_task(gid,url,status,next_attempt_at,updated_at) SELECT i.gid,MIN(i.url),'PENDING',?,? FROM rss_item i JOIN rss_subscription s ON s.id=i.subscription_id LEFT JOIN rss_download_task t ON t.gid=i.gid WHERE t.gid IS NULL AND i.eligible=TRUE AND s.enabled=TRUE AND s.deleted=FALSE AND s.auto_download=TRUE GROUP BY i.gid",now,now);
    }
    /**
     * 在分发锁保护下挑选一批可下载任务并创建批次，受最大活跃批次数与批量大小限制。
     *
     * @return 新建的批次；没有可下载任务或活跃批次已满时返回 {@code null}
     */
    public Batch prepareBatch() {
        return tx.execute(status -> {
            db.queryForObject("SELECT id FROM rss_dispatch_lock WHERE id=1 FOR UPDATE",Integer.class);
            Long active = db.queryForObject("SELECT COUNT(*) FROM rss_batch WHERE status IN ('DISPATCHING','RUNNING')",Long.class);
            if (active >= config.getMaxActiveBatches()) return null;
            long now = System.currentTimeMillis();
            var rows = db.query("SELECT t.gid,t.url FROM rss_download_task t WHERE t.status IN ('PENDING','RETRY') AND t.next_attempt_at<=? AND EXISTS (SELECT 1 FROM rss_item i JOIN rss_subscription s ON i.subscription_id=s.id WHERE i.gid=t.gid AND i.eligible=TRUE AND s.enabled=TRUE AND s.deleted=FALSE AND s.auto_download=TRUE) ORDER BY t.next_attempt_at,t.gid LIMIT ? FOR UPDATE",ROW,now,Math.max(1,Math.min(25,config.getBatchSize())));
            if (rows.isEmpty()) return null;
            String id = UUID.randomUUID().toString(), workflow = "rss-batch-"+id;
            db.update("INSERT INTO rss_batch(id,workflow_id,status,created_at) VALUES(?,?,'DISPATCHING',?)",id,workflow,now);
            for (var row : rows) db.update("UPDATE rss_download_task SET status='QUEUED',batch_id=?,attempts=attempts+1,updated_at=?,last_error=NULL WHERE gid=?",id,now,row.get("gid"));
            return new Batch(id,workflow,null,"DISPATCHING",now,rows.stream().map(r -> (String) r.get("url")).toList());
        });
    }
    /**
     * 查询处于分发中或运行中的批次及其下载地址。
     *
     * @return 活跃批次列表，按创建时间升序
     */
    public List<Batch> batches() {
        return db.query("SELECT * FROM rss_batch WHERE status IN ('DISPATCHING','RUNNING') ORDER BY created_at LIMIT 100",ROW).stream().map(r -> new Batch((String)r.get("id"),(String)r.get("workflowId"),(String)r.get("runId"),(String)r.get("status"),number(r,"createdAt"),db.query("SELECT url FROM rss_download_task WHERE batch_id=? ORDER BY gid",(rs,n)->rs.getString(1),r.get("id")))).toList();
    }
    /**
     * 把批次标记为运行中并记录运行标识。
     *
     * @param b   批次
     * @param run 运行标识
     */
    public void started(Batch b,String run) { db.update("UPDATE rss_batch SET status='RUNNING',run_id=?,last_error=NULL WHERE id=?",run,b.id()); }

    /**
     * 记录批次级错误信息。
     *
     * @param b     批次
     * @param error 错误信息，超长时截断
     */
    public void batchError(Batch b,String error) { db.update("UPDATE rss_batch SET last_error=? WHERE id=?",shortError(error),b.id()); }

    /**
     * 查询批次内的全部下载任务。
     *
     * @param b 批次
     * @return 任务列表
     */
    public List<Task> tasks(Batch b) { return db.query("SELECT gid,attempts,status FROM rss_download_task WHERE batch_id=?",(rs,n)->new Task(rs.getLong(1),rs.getInt(2),rs.getString(3)),b.id()); }

    /**
     * 更新任务状态，仅在尝试次数与当前状态仍匹配时生效，避免并发覆盖。
     *
     * @param task  任务
     * @param state 新状态
     * @param error 错误信息，为空表示无错误
     */
    public void taskState(Task task,String state,String error) {
        db.update("UPDATE rss_download_task SET status=?,last_error=?,updated_at=? WHERE gid=? AND attempts=? AND status=?",state,shortError(error),System.currentTimeMillis(),task.gid(),task.attempts(),task.status());
    }
    /**
     * 按尝试次数计算退避时间并重排任务；达到最大尝试次数时标记为失败。
     *
     * @param task   任务
     * @param reason 重试原因
     */
    public void retryTask(Task task,String reason) {
        long now = System.currentTimeMillis();
        db.update("UPDATE rss_download_task SET status=?,next_attempt_at=?,updated_at=?,last_error=? WHERE gid=? AND attempts=? AND status=?", task.attempts() >= config.getMaxAttempts() ? "FAILED" : "RETRY",now+Math.min(360,5*(1L << Math.min(task.attempts(),6)))*60000L,now,shortError(reason),task.gid(),task.attempts(),task.status());
    }
    /**
     * 把批次标记为已完成。
     *
     * @param b 批次
     */
    public void finishBatch(Batch b) { db.update("UPDATE rss_batch SET status='DONE' WHERE id=?",b.id()); }

    /**
     * 查询处于待审核或等待既有画廊状态的滞留任务。
     *
     * @return 最多 100 条滞留任务，按更新时间升序
     */
    public List<Task> heldTasks() { return db.query("SELECT gid,attempts,status FROM rss_download_task WHERE status IN ('REVIEW_REQUIRED','WAITING_EXISTING') ORDER BY updated_at LIMIT 100",(rs,n)->new Task(rs.getLong(1),rs.getInt(2),rs.getString(3))); }

    /**
     * 手动重试订阅下失败、重试、冲突或被阻断的任务与合集归位任务。
     *
     * @param id 订阅主键
     */
    public void retry(String id) {
        require(id);
        tx.executeWithoutResult(status -> {
            // 保持原样的任务也允许手动重试：管理员可能已移除原有的合集归属。
            db.update("UPDATE rss_collection_task SET status='WAITING',attempts=0,next_attempt_at=0,last_error=NULL WHERE subscription_id=? AND status IN ('FAILED','RETRY','CONFLICT','SKIPPED_EXISTING')", id);
            db.update("UPDATE eh_galleries SET download_status='未下载' WHERE download_status IN ('BLOCKED','阻断') AND gid IN (SELECT t.gid FROM rss_download_task t JOIN rss_item i ON t.gid=i.gid WHERE i.subscription_id=? AND t.status='BLOCKED') AND gid NOT IN (SELECT gid FROM eh_download_permit)",id);
            db.update("UPDATE rss_download_task SET status='PENDING',attempts=0,next_attempt_at=0,last_error=NULL WHERE status IN ('FAILED','RETRY','BLOCKED') AND gid IN (SELECT gid FROM rss_item WHERE subscription_id=?)",id);
        });
    }
}
