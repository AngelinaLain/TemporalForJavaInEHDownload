package com.checker.service.content;

import com.checker.service.workflow.ComicContentWorkflow;
import com.checker.shared.Constants;
import io.temporal.client.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class ComicQueue {
    private final JdbcTemplate db;
    private final WorkflowClient workflows;
    @Value("${comic.content.auto:false}") private boolean auto;
    @Value("${comic.content.prompt-version:1}") private String promptVersion;

    public void onArchived(long gid) {
        if (!auto) return;
        try { submit(gid,"STANDARD","auto","rtl",false); }
        catch (RuntimeException failure) { log.warn("正文任务未排入队列，GID {}",gid); }
    }

    public int submit(long gid, String mode, String lang, String direction, boolean retry) {
        if (gid<=0 || !Set.of("FAST","STANDARD","DEEP").contains(mode)
                || !Set.of("ja","ja-vert","zh","zh-vert","auto","en").contains(lang)
                || !Set.of("rtl","ltr").contains(direction)) throw new IllegalArgumentException("任务参数错误");
        var run=UUID.randomUUID().toString();
        if (retry) {
            return db.update("""
                UPDATE eh_comic_content SET run_id=?, mode=?, lang=?, direction=?, prompt_version=?,
                status='QUEUED',last_error=NULL,processed=0,total=0,failures=NULL,
                original_summary=(SELECT g.summary FROM eh_galleries g WHERE g.gid=eh_comic_content.gid),
                original_source=(SELECT g.summary_source FROM eh_galleries g WHERE g.gid=eh_comic_content.gid),
                current_summary=NULL,archive_prior=NULL,komga_prior=NULL,archive_status='OFF',komga_status='OFF',
                draft=NULL,models=NULL,source=NULL,duration_ms=0,timing=NULL,sync_from=NULL
                WHERE gid=? AND status IN ('FAILED','REVIEW','DRAFT','REVOKED')
                AND archive_status NOT IN ('PENDING','RUNNING','FAILED') AND komga_status NOT IN ('PENDING','RUNNING','FAILED')
                """,run,mode,lang,direction,promptVersion,gid);
        }
        return db.update("""
            INSERT INTO eh_comic_content(gid,run_id,mode,lang,direction,prompt_version,status,original_summary,original_source)
            SELECT gid,?,?,?,?,?,'QUEUED',summary,summary_source FROM eh_galleries WHERE gid=? AND filename IS NOT NULL
            AND filename<>'' AND NOT EXISTS (SELECT 1 FROM eh_comic_content WHERE gid=?)
            """,run,mode,lang,direction,promptVersion,gid,gid);
    }

    public int history(int size,String mode,String lang,String direction) {
        List<Long> ids=db.queryForList("""
            SELECT g.gid FROM eh_galleries g LEFT JOIN eh_comic_content c ON c.gid=g.gid
            WHERE g.filename<>'' AND g.duplicate_of_gid IS NULL AND c.gid IS NULL ORDER BY g.gid LIMIT ?
            """,Long.class,Math.max(1,Math.min(500,size)));
        int count=0;
        for(long gid:ids) count+=submit(gid,mode,lang,direction,false);
        return count;
    }

    /** 持久队列限制单机同时只分析一本。启动中断时按同一工作流 ID 恢复。 */
    @Scheduled(fixedDelay=10000,initialDelay=25000)
    public void dispatch() {
        var rows=db.queryForList("""
            SELECT gid,run_id,status,TIMESTAMPDIFF(MINUTE,updated_at,NOW()) AS idle
            FROM eh_comic_content WHERE status IN ('QUEUED','STARTING','RUNNING')
            ORDER BY status='QUEUED',updated_at LIMIT 1
            """);
        if (rows.isEmpty()) return;
        var row=rows.get(0);
        String run=(String)row.get("run_id"), id="COMIC_CONTENT_UNDERSTANDING-"+run;
        long gid=((Number)row.get("gid")).longValue();
        if ("RUNNING".equals(row.get("status")) || ("STARTING".equals(row.get("status")) && ((Number)row.get("idle")).intValue()>=20)) {
            if (((Number)row.get("idle")).intValue()<20) return;
            try {
                workflows.newUntypedWorkflowStub(id).getResult(1,java.util.concurrent.TimeUnit.MILLISECONDS,Void.class);
            } catch (java.util.concurrent.TimeoutException active) { return; }
            catch (WorkflowFailedException | WorkflowNotFoundException stopped) { /* 允许人工重试 */ }
            db.update("UPDATE eh_comic_content SET status='FAILED',last_error='任务中断，请重试' WHERE run_id=? AND status IN ('STARTING','RUNNING')",run);
            return;
        }
        if ("QUEUED".equals(row.get("status")) &&
                db.update("UPDATE eh_comic_content SET status='STARTING' WHERE run_id=? AND status='QUEUED'",run)==0) return;
        var stub=workflows.newWorkflowStub(ComicContentWorkflow.class,WorkflowOptions.newBuilder()
                .setTaskQueue(Constants.TASK_QUEUE).setWorkflowId(id)
                .setWorkflowIdReusePolicy(io.temporal.api.enums.v1.WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                .build());
        try { WorkflowClient.start(stub::analyzeComic,gid,run); }
        catch (WorkflowExecutionAlreadyStarted ignored) { }
        catch (RuntimeException unavailable) { log.warn("正文任务等待 Temporal，GID {}",gid); }
    }
}
