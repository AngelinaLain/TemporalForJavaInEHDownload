package com.checker.manager.workflow;

import com.checker.config.workflow.EhWorkflowConfig;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.client.WorkflowClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.Optional;

/** 基于数据库的全局下载许可，供 RSS、手动检索和重试在各工作进程间共享同一并发上限。 */
@Slf4j
@Service
public class DownloadPermitService {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final EhWorkflowConfig config;
    private final WorkflowClient workflows;
    /**
     * 注入数据库模板、事务模板、工作流配置与工作流客户端。
     *
     * @param db 数据库访问模板
     * @param manager 事务管理器，用于构造许可申请所需的事务模板
     * @param config 工作流配置，提供最大下载并发数
     * @param workflows 工作流客户端，用于核对持有者状态
     */
    public DownloadPermitService(JdbcTemplate db, PlatformTransactionManager manager, EhWorkflowConfig config, WorkflowClient workflows) {
        this.db=db; this.tx=new TransactionTemplate(manager); this.config=config; this.workflows=workflows;
    }

    /**
     * 在事务内申请指定画廊的下载许可，并保证全局活跃许可不超过配置的并发上限。
     *
     * @param gid 画廊 GID
     * @param workflow 申请方工作流标识
     * @param run 申请方运行标识
     * @return 申请结果，取值 FINISHED（已入库）、BUSY（被占用或已达上限）、ACQUIRED（已获得）
     */
    public String acquire(Long gid,String workflow,String run) {
        return tx.execute(status -> {
            db.queryForObject("SELECT id FROM eh_download_permit_lock WHERE id=1 FOR UPDATE",Integer.class);
            var state = db.query("SELECT download_status FROM eh_galleries WHERE gid=?",(rs,n)->rs.getString(1),gid);
            if (!state.isEmpty() && ("IMPORTED".equals(state.get(0)) || "已入库".equals(state.get(0)))) return "FINISHED";
            db.update("INSERT IGNORE INTO eh_download_permit(gid,workflow_id,run_id,active,created_at) VALUES(?,?,?,FALSE,?)",gid,workflow,run,System.currentTimeMillis());
            var owners = db.query("SELECT workflow_id,run_id,active FROM eh_download_permit WHERE gid=?",(rs,n)->new Owner(gid,rs.getString(1),rs.getString(2),rs.getBoolean(3)),gid);
            if (owners.isEmpty()) return "BUSY";
            Owner owner=owners.get(0);
            if (!owner.workflow().equals(workflow) || !owner.run().equals(run)) return "BUSY";
            if (owner.active()) return "ACQUIRED";
            if (db.queryForObject("SELECT COUNT(*) FROM eh_download_permit WHERE active=TRUE",Long.class) >= Math.max(1,config.getMaxConcurrency())) return "BUSY";
            db.update("UPDATE eh_download_permit SET active=TRUE WHERE gid=? AND workflow_id=? AND run_id=?",gid,workflow,run);
            return "ACQUIRED";
        });
    }
    /**
     * 释放指定运行持有的下载许可。
     *
     * @param gid 画廊 GID
     * @param workflow 持有方工作流标识
     * @param run 持有方运行标识
     */
    public void release(Long gid,String workflow,String run) {
        db.update("DELETE FROM eh_download_permit WHERE gid=? AND workflow_id=? AND run_id=?",gid,workflow,run);
    }

    /**
     * 判断画廊当前是否已被某个运行占用下载许可。
     *
     * @param gid 画廊 GID
     * @return 存在许可记录时返回 {@code true}
     */
    public boolean hasOwner(long gid) { return db.queryForObject("SELECT COUNT(*) FROM eh_download_permit WHERE gid=?",Long.class,gid)>0; }

    /** 下载许可的持有者信息，用于核对工作流是否仍在运行。 */
    record Owner(long gid,String workflow,String run,boolean active) {}

    /**
     * 定时核对许可持有者对应的工作流，回收已结束运行遗留的许可并回写下载失败状态。
     */
    @Scheduled(fixedDelayString="${rss.permit-recovery-ms:60000}",initialDelay=60000)
    public void recoverClosedOwners() {
        var owners=db.query("SELECT gid,workflow_id,run_id,active FROM eh_download_permit ORDER BY created_at LIMIT 200",(rs,n)->new Owner(rs.getLong(1),rs.getString(2),rs.getString(3),rs.getBoolean(4)));
        for (Owner owner:owners) {
            try {
                var execution=workflows.newUntypedWorkflowStub(owner.workflow(),Optional.of(owner.run()),Optional.empty()).describe();
                if (execution.getStatus()==WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_RUNNING || execution.getCloseTime()==null
                        || execution.getCloseTime().isAfter(Instant.now().minusSeconds(360))) continue;
                tx.executeWithoutResult(status -> {
                    db.queryForObject("SELECT id FROM eh_download_permit_lock WHERE id=1 FOR UPDATE",Integer.class);
                    int removed=db.update("DELETE FROM eh_download_permit WHERE gid=? AND workflow_id=? AND run_id=?",owner.gid(),owner.workflow(),owner.run());
                    if (removed==1) db.update("UPDATE eh_galleries SET download_status='下载失败' WHERE gid=? AND download_status IN ('DOWNLOADING','下载中')",owner.gid());
                });
            } catch (Exception e) {
                // An RPC failure or missing retained history is not proof that a downloader stopped.
                log.warn("无法确认下载许可持有者状态，保留许可 gid={}: {}",owner.gid(),e.getClass().getSimpleName());
            }
        }
    }
}
