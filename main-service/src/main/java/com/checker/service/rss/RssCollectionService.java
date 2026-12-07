package com.checker.service.rss;

import com.checker.config.rss.RssConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Durable, independent collection placement. These jobs never change download state or start downloads.
 *
 * <p>归位前先通过 {@link RssPlacementResolver} 匹配已有画廊：匹配成功时归属的是既有画廊，
 * 订阅未开启归合集时任务会被取消，已有归属的画廊保持原样。</p>
 */
@Slf4j
@Service
public class RssCollectionService {
    private static final int MAX_ATTEMPTS = 5;
    private static final long POLL_DELAY = 60_000L;
    private static final String ACTIVE_HIT = """
            s.enabled=TRUE AND s.deleted=FALSE AND s.collection_enabled=TRUE
            AND s.collection_id IS NOT NULL AND i.revision=s.revision AND i.eligible=TRUE
            """;
    private static final String VALID_TASK = """
            EXISTS (SELECT 1 FROM rss_subscription s JOIN rss_item i ON i.subscription_id=s.id
              WHERE s.id=t.subscription_id AND s.revision=t.revision AND s.collection_id=t.collection_id
                AND i.gid=t.gid AND s.enabled=TRUE AND s.deleted=FALSE AND s.collection_enabled=TRUE
                AND i.revision=s.revision AND i.eligible=TRUE)
            """;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final RssCollectionArchiveService archives;
    private final RssPlacementResolver placements;
    private final TaskExecutor executor;
    private final RssConfig config;
    private final AtomicBoolean running = new AtomicBoolean();

    /**
     * 一次归位任务的目标订阅与目标合集。
     *
     * @param subscriptionId 订阅 ID
     * @param revision       订阅修订版本
     * @param collectionId   目标合集 ID
     */
    record Target(String subscriptionId, int revision, long collectionId) {}
    /**
     * 任务执行时读到的画廊状态。
     *
     * @param status      画廊当前状态
     * @param duplicateOf 重复画廊指向的 GID
     */
    record Gallery(String status, Long duplicateOf) {}
    /**
     * 画廊与合集的成员关系。
     *
     * @param collectionId 合集 ID
     * @param signature    成员关系签名，用于判断是否需要更新
     */
    record Membership(long collectionId, String signature) {}
    /**
     * 一条待处理的归位任务。
     *
     * @param subscriptionId 订阅 ID
     * @param gid            画廊 GID
     * @param collectionId   目标合集 ID
     * @param revision       订阅修订版本
     * @param status         任务状态
     * @param attempts       已尝试次数
     * @param updatedAt      最近更新时间戳
     * @param signature      任务签名
     * @param placementGid   归位目标画廊 GID
     * @param matchSource    匹配来源
     * @param reviewId       关联的人工复核记录 ID
     */
    record Task(String subscriptionId, long gid, long collectionId, int revision, String status,
                int attempts, long updatedAt, String signature,
                Long placementGid, String matchSource, Long reviewId) {}
    /**
     * 写入前已准备好的任务与签名。
     *
     * @param task      任务
     * @param signature 任务签名
     */
    record Prepared(Task task, String signature) {}
    /**
     * 本次任务的归位结论。
     *
     * @param status 任务应停留的状态
     * @param reason 结论说明
     */
    record Decision(String status, String reason) {}

    private static final RowMapper<Task> TASK_ROW = (rs, row) -> new Task(
            rs.getString("subscription_id"), rs.getLong("gid"), rs.getLong("collection_id"),
            rs.getInt("revision"), rs.getString("status"), rs.getInt("attempts"),
            rs.getLong("updated_at"), rs.getString("placement_signature"),
            nullableLong(rs, "placement_gid"), rs.getString("match_source"), nullableLong(rs, "review_id"));

    /**
     * 注入数据库、事务管理器、归档、归位、执行器与 RSS 配置。
     *
     * @param db         数据库访问模板
     * @param manager    平台事务管理器
     * @param archives   RSS 合集归档服务
     * @param placements RSS 归位解析器
     * @param executor   后台任务执行器
     * @param config     RSS 配置
     */
    public RssCollectionService(JdbcTemplate db, PlatformTransactionManager manager,
                                RssCollectionArchiveService archives, RssPlacementResolver placements,
                                @Qualifier("backgroundTaskExecutor") TaskExecutor executor, RssConfig config) {
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.archives = archives;
        this.placements = placements;
        this.executor = executor;
        this.config = config;
    }

    /**
     * 归位前只改数据库，不调用存储或 Komga 接口。
     * 匹配到既有画廊时直接把该画廊加入合集，重复版本本身不再单独建立归属。
     *
     * @param gid 画廊 GID
     */
    public void assignForGallery(long gid) {
        if (!config.isEnabled()) return;
        RssPlacementResolver.Decision placement = placements.resolve(gid);
        if (!placement.ready()) return;
        tx.executeWithoutResult(status -> assign(gid, placement.placementGid()));
    }

    /**
     * 定时整理已入库但尚未归入合集的订阅画廊，同一时间只允许一个任务运行。
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void schedule() {
        if (!config.isEnabled() || !running.compareAndSet(false, true)) return;
        try {
            executor.execute(() -> {
                try { runOnce(); }
                catch (Exception failure) { log.warn("RSS 合集归档维护失败，将在下次恢复: {}", failure.getClass().getSimpleName()); }
                finally { running.set(false); }
            });
        } catch (RuntimeException rejected) {
            running.set(false);
            log.warn("RSS 合集归档后台队列暂不可用，将在下次重试");
        }
    }

    /** One connection owns the MySQL advisory lock until the batch finishes or the process disconnects. */
    void runOnce() {
        if (!config.isEnabled()) return;
        try (Connection connection = Objects.requireNonNull(db.getDataSource()).getConnection()) {
            String lockName = "rss-collection-" + Integer.toHexString(Objects.toString(connection.getCatalog(), "").hashCode());
            if (!lock(connection, "GET_LOCK", lockName)) return;
            try {
                enqueue();
                List<Task> tasks = db.query("SELECT t.* FROM rss_collection_task t WHERE " + VALID_TASK + """
                         AND t.status IN ('WAITING','WAITING_IMPORT','WAITING_KOMGA','WAITING_REVIEW','RETRY','RUNNING')
                         AND t.next_attempt_at<=? ORDER BY t.next_attempt_at,t.updated_at,t.subscription_id,t.gid LIMIT 50
                        """, TASK_ROW, System.currentTimeMillis());
                for (Task task : tasks) {
                    if (!config.isEnabled()) break;
                    process(task);
                }
            } finally {
                if (!lock(connection, "RELEASE_LOCK", lockName)) log.warn("RSS 合集归档数据库锁已失效");
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("RSS 合集归档数据库锁不可用", failure);
        }
    }

    private static boolean lock(Connection connection, String function, String name) throws SQLException {
        String sql = "GET_LOCK".equals(function) ? "SELECT GET_LOCK(?,0)" : "SELECT RELEASE_LOCK(?)";
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, name);
            try (var result = statement.executeQuery()) { return result.next() && result.getInt(1) == 1; }
        }
    }

    /** Reconcile current settings even when the feed no longer contains the imported gallery. */
    void enqueue() {
        long now = System.currentTimeMillis();
        db.update("""
                INSERT IGNORE INTO rss_collection_task(subscription_id,gid,collection_id,revision,status,updated_at)
                SELECT s.id,i.gid,s.collection_id,s.revision,'WAITING',? FROM rss_item i
                JOIN rss_subscription s ON s.id=i.subscription_id WHERE
                """ + ACTIVE_HIT, now);
        // A later query revision may rediscover the same gallery/target. Old revisions never resume by themselves.
        db.update("""
                UPDATE rss_collection_task t JOIN rss_subscription s ON s.id=t.subscription_id
                JOIN rss_item i ON i.subscription_id=s.id AND i.gid=t.gid AND i.revision=s.revision
                SET t.revision=s.revision,t.status='WAITING',t.attempts=0,t.next_attempt_at=0,t.updated_at=?,t.last_error=NULL
                WHERE s.collection_id=t.collection_id AND
                """ + ACTIVE_HIT + " AND (t.revision<>s.revision OR t.status='CANCELLED')", now);
        db.update("""
                UPDATE rss_collection_task t SET t.status='CANCELLED',t.updated_at=?,t.last_error='订阅已暂停、删除或条件/目标已变更'
                WHERE t.status IN ('WAITING','WAITING_IMPORT','WAITING_KOMGA','WAITING_REVIEW','RETRY','RUNNING') AND NOT
                """ + VALID_TASK, now);
        // Only layout changes reopen a completed job. A removed/moved membership is checked as a conflict below.
        db.update("""
                UPDATE rss_collection_task t LEFT JOIN eh_gallery_collection_items ci ON ci.gid=COALESCE(t.placement_gid,t.gid)
                LEFT JOIN eh_gallery_collections c ON c.id=ci.collection_id
                SET t.status='WAITING',t.attempts=0,t.next_attempt_at=0,t.updated_at=?,t.last_error=NULL
                WHERE t.status='SYNCED' AND
                """ + VALID_TASK + """
                 AND (ci.gid IS NULL OR ci.collection_id<>t.collection_id OR t.placement_signature IS NULL
                      OR BINARY t.placement_signature<>BINARY CONCAT(c.id,':',c.name,':',ci.sort_order))
                """, now);
    }

    void process(Task candidate) {
        Prepared prepared = tx.execute(status -> prepare(candidate));
        if (prepared == null) return;
        Task task = prepared.task();
        try {
            // Recheck immediately before external effects; a paused/revised pending task must not move files.
            if (!current(task)) {
                finish(task, "CANCELLED", task.attempts(), 0, "订阅已暂停、删除或条件/目标已变更", prepared.signature());
                return;
            }
            long placementGid = task.placementGid() == null ? task.gid() : task.placementGid();
            boolean complete = archives.synchronize(placementGid, task.collectionId());
            finish(task, complete ? "SYNCED" : "WAITING_KOMGA", 0,
                    complete ? 0 : System.currentTimeMillis() + POLL_DELAY, null, prepared.signature());
        } catch (Exception failure) {
            int attempts = task.attempts() + 1;
            finish(task, attempts >= MAX_ATTEMPTS ? "FAILED" : "RETRY", attempts,
                    System.currentTimeMillis() + retryDelay(attempts), safeError(failure), prepared.signature());
        }
    }

    private Prepared prepare(Task candidate) {
        List<Task> rows = db.query("""
                SELECT * FROM rss_collection_task WHERE subscription_id=? AND gid=? AND collection_id=? FOR UPDATE
                """, TASK_ROW, candidate.subscriptionId(), candidate.gid(), candidate.collectionId());
        if (rows.isEmpty()) return null;
        Task task = rows.get(0);
        if (task.revision() != candidate.revision() || task.updatedAt() != candidate.updatedAt()
                || !task.status().equals(candidate.status()) || !current(task)) return null;

        // 先匹配已有画廊：匹配成功时归位对象是既有画廊，而不是重复下载的订阅画廊。
        RssPlacementResolver.Decision placement = placements.resolve(task.gid());
        if (!placement.ready()) {
            long next = placement.terminal() ? 0 : System.currentTimeMillis() + POLL_DELAY;
            finish(task, placement.status(), task.attempts(), next, placement.reason(), task.signature(), placement);
            return null;
        }
        long placementGid = placement.placementGid();
        List<Gallery> galleries = gallery(placementGid, true);
        Gallery gallery = galleries.isEmpty() ? null : galleries.get(0);
        Membership membership = membership(placementGid);
        // 匹配到的既有画廊已经归属其他合集：保持原样，不再调整归档。
        if (placement.source() != RssPlacementResolver.MatchSource.SELF
                && membership != null && membership.collectionId() != task.collectionId()) {
            finish(task, "SKIPPED_EXISTING", task.attempts(), 0,
                    "匹配的既有画廊已归入其他合集，保持原样", membership.signature(), placement);
            return null;
        }
        boolean permitted = db.queryForObject("SELECT COUNT(*) FROM eh_download_permit WHERE gid=?", Long.class, placementGid) > 0;
        Decision decision = readiness(gallery, membership, task.collectionId(), permitted, task.signature());
        if (decision == null && membership == null) {
            assign(task.gid(), placementGid);
            membership = membership(placementGid);
            decision = readiness(gallery, membership, task.collectionId(), permitted, task.signature());
            if (decision == null && membership == null) decision = new Decision("CONFLICT", "目标合集不存在或无法建立归属，保留原归档");
        }
        if (decision != null) {
            finish(task, decision.status(), task.attempts(), System.currentTimeMillis() + POLL_DELAY,
                    decision.reason(), task.signature(), placement);
            return null;
        }
        long now = System.currentTimeMillis();
        int changed = db.update("""
                UPDATE rss_collection_task SET status='RUNNING',updated_at=?,next_attempt_at=?,last_error=NULL,placement_signature=?,
                  placement_gid=?,match_source=?,match_reason=?,review_id=?
                WHERE subscription_id=? AND gid=? AND collection_id=? AND revision=? AND status=? AND updated_at=?
                """, now, now + POLL_DELAY, membership.signature(),
                placementGid, placement.source().name(), clip(placement.reason()), placement.reviewId(),
                task.subscriptionId(), task.gid(), task.collectionId(), task.revision(), task.status(), task.updatedAt());
        return changed == 0 ? null : new Prepared(new Task(task.subscriptionId(), task.gid(), task.collectionId(),
                task.revision(), "RUNNING", task.attempts(), now, membership.signature(),
                placementGid, placement.source().name(), placement.reviewId()), membership.signature());
    }

    static Decision readiness(Gallery gallery, Membership membership, long target, boolean downloadPermit, String previousSignature) {
        if (gallery == null) return new Decision("WAITING_IMPORT", "等待画廊下载及 Komga 入库");
        if (gallery.duplicateOf() != null) return new Decision("CONFLICT", "画廊为其他版本的重复项，保留当前归档，请人工确认合集归属");
        if (membership != null && membership.collectionId() != target) return new Decision("CONFLICT", "画廊已有其他合集归属，保留现有归档");
        if (membership == null && previousSignature != null) return new Decision("CONFLICT", "画廊原合集归属已被移除，保留当前归档");
        if (!("IMPORTED".equals(gallery.status()) || "已入库".equals(gallery.status())) || downloadPermit) {
            return new Decision("WAITING_IMPORT", "等待入库完成及下载许可释放");
        }
        return null;
    }

    private List<Gallery> gallery(long gid, boolean forUpdate) {
        return db.query("SELECT download_status,duplicate_of_gid FROM eh_galleries WHERE gid=?" + (forUpdate ? " FOR UPDATE" : ""),
                (rs, row) -> new Gallery(rs.getString(1), rs.getObject(2) == null ? null : rs.getLong(2)), gid);
    }

    private Membership membership(long gid) {
        List<Membership> rows = db.query("""
                SELECT ci.collection_id,CONCAT(c.id,':',c.name,':',ci.sort_order) FROM eh_gallery_collection_items ci
                JOIN eh_gallery_collections c ON c.id=ci.collection_id WHERE ci.gid=?
                """, (rs, row) -> new Membership(rs.getLong(1), rs.getString(2)), gid);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean current(Task task) {
        return db.queryForObject("SELECT COUNT(*) FROM rss_collection_task t WHERE t.subscription_id=? AND t.gid=? AND t.collection_id=? AND t.revision=? AND " + VALID_TASK,
                Long.class, task.subscriptionId(), task.gid(), task.collectionId(), task.revision()) > 0;
    }

    private void finish(Task task, String state, int attempts, long next, String reason, String signature) {
        finish(task, state, attempts, next, reason, signature, null);
    }

    private void finish(Task task, String state, int attempts, long next, String reason, String signature,
                        RssPlacementResolver.Decision placement) {
        if (placement == null) {
            db.update("""
                    UPDATE rss_collection_task SET status=?,attempts=?,next_attempt_at=?,updated_at=?,last_error=?,placement_signature=?
                    WHERE subscription_id=? AND gid=? AND collection_id=? AND revision=? AND status=? AND updated_at=?
                    """, state, attempts, next, System.currentTimeMillis(), reason, signature, task.subscriptionId(), task.gid(),
                    task.collectionId(), task.revision(), task.status(), task.updatedAt());
            return;
        }
        db.update("""
                UPDATE rss_collection_task SET status=?,attempts=?,next_attempt_at=?,updated_at=?,last_error=?,placement_signature=?,
                  placement_gid=?,match_source=?,match_reason=?,review_id=?
                WHERE subscription_id=? AND gid=? AND collection_id=? AND revision=? AND status=? AND updated_at=?
                """, state, attempts, next, System.currentTimeMillis(), reason, signature,
                placement.placementGid(), placement.source().name(), clip(placement.reason()), placement.reviewId(),
                task.subscriptionId(), task.gid(), task.collectionId(), task.revision(), task.status(), task.updatedAt());
    }

    /**
     * 把订阅命中对应的合集写入归位对象；匹配到既有画廊时写入既有画廊，而不是重复版本。
     */
    private void assign(long rssGid, long targetGid) {
        List<Gallery> galleries = gallery(targetGid, true);
        if (galleries.isEmpty() || galleries.get(0).duplicateOf() != null || membership(targetGid) != null) return;
        List<Target> targets = db.query("""
                SELECT s.id,s.revision,s.collection_id FROM rss_item i
                JOIN rss_subscription s ON s.id=i.subscription_id
                WHERE i.gid=? AND
                """ + ACTIVE_HIT + " ORDER BY i.discovered_at,s.id LIMIT 1 FOR UPDATE",
                (rs, row) -> new Target(rs.getString(1), rs.getInt(2), rs.getLong(3)), rssGid);
        if (targets.isEmpty()) return;
        long collectionId = targets.get(0).collectionId();
        List<Long> collections = db.query("SELECT id FROM eh_gallery_collections WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getLong(1), collectionId);
        if (collections.isEmpty()) return;
        List<Integer> orders = db.queryForList(
                "SELECT sort_order FROM eh_gallery_collection_items WHERE collection_id=? ORDER BY sort_order DESC,gid DESC LIMIT 1 FOR UPDATE",
                Integer.class, collectionId);
        int nextOrder = orders.isEmpty() ? 0 : orders.get(0) + 1;
        int inserted = db.update("""
                INSERT IGNORE INTO eh_gallery_collection_items(collection_id,gid,sort_order,added_source)
                VALUES(?,?,?,'RSS')
                """, collectionId, targetGid, nextOrder);
        if (inserted > 0) db.update("UPDATE eh_gallery_collections SET updated_at=CURRENT_TIMESTAMP WHERE id=?", collectionId);
    }

    static long retryDelay(int attempts) { return Math.min(3_600_000L, 60_000L << Math.min(Math.max(0, attempts - 1), 6)); }

    static String safeError(Exception error) {
        // Storage and HTTP exceptions may include credentials/paths. Persist a safe category, not raw remote text.
        return "合集归档失败（" + error.getClass().getSimpleName() + "），将按退避策略重试；达到 5 次后需手动重试";
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        Object value = rs.getObject(column);
        return value == null ? null : ((Number) value).longValue();
    }

    /** 匹配依据可能包含去重原因，按列宽截断避免严格模式下写入失败。 */
    private static String clip(String reason) {
        if (reason == null) return null;
        return reason.length() <= 500 ? reason : reason.substring(0, 500);
    }
}
