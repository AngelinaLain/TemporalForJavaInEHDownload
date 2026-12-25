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
    private final ComicPromptService prompts;
    @Value("${comic.content.auto:false}") private boolean auto;

    @Value("${comic.content.algorithm:1}") private int defaultAlgorithm=1;

    public void onArchived(long gid) {
        if (!auto) return;
        try { submit(gid,"STANDARD","auto",defaultAlgorithm>=2?"auto":"rtl",false,null,defaultAlgorithm,"auto"); }
        catch (RuntimeException failure) { log.warn("正文任务未排入队列，GID {}",gid); }
    }

    public int submit(long gid, String mode, String lang, String direction, boolean retry) {
        return submit(gid,mode,lang,direction,retry,null);
    }

    public int submit(long gid, String mode, String lang, String direction, boolean retry, Integer promptVersion) {
        return submit(gid,mode,lang,direction,retry,promptVersion,1,"auto");
    }

    @org.springframework.transaction.annotation.Transactional
    public int submit(long gid,String mode,String lang,String direction,boolean retry,Integer promptVersion,
                      int algorithm,String orientation) {
        if (lang==null || mode==null || direction==null || orientation==null ||
                algorithm<1 || algorithm>4 || !Set.of("auto","mixed","horizontal","vertical").contains(orientation)
                || algorithm==1 && !"auto".equals(orientation)
                || algorithm>=2 && lang.endsWith("-vert")) throw new IllegalArgumentException("版本或排版参数错误");
        if (gid<=0 || !Set.of("FAST","STANDARD","DEEP").contains(mode)
                || !Set.of("ja","ja-vert","zh","zh-vert","auto","en").contains(lang)
                || !(Set.of("rtl","ltr").contains(direction) || algorithm>=2 && "auto".equals(direction))) throw new IllegalArgumentException("任务参数错误");
        String version=resolvePromptVersion(promptVersion);
        var run=UUID.randomUUID().toString();
        if (retry) {
            db.update("""
                INSERT INTO eh_comic_analysis_run(run_id,gid,algorithm_version,prompt_version,mode,status,draft,quality,models,options)
                SELECT run_id,gid,algorithm_version,prompt_version,mode,status,draft,quality,models,
                       JSON_OBJECT('direction',direction,'orientation',orientation,'lang',lang)
                FROM eh_comic_content WHERE gid=? AND status IN ('FAILED','REVIEW','DRAFT','REVOKED')
                AND archive_status NOT IN ('PENDING','RUNNING','FAILED') AND komga_status NOT IN ('PENDING','RUNNING','FAILED')
                ON DUPLICATE KEY UPDATE gid=eh_comic_analysis_run.gid
                """,gid);
            return db.update("""
                UPDATE eh_comic_content SET run_id=?, mode=?, lang=?, direction=?, prompt_version=?,
                algorithm_version=?,orientation=?,quality=NULL,status='QUEUED',last_error=NULL,processed=0,total=0,failures=NULL,
                stage=NULL,stage_done=0,stage_total=0,stage_attempt=1,
                original_summary=(SELECT g.summary FROM eh_galleries g WHERE g.gid=eh_comic_content.gid),
                original_source=(SELECT g.summary_source FROM eh_galleries g WHERE g.gid=eh_comic_content.gid),
                current_summary=NULL,archive_prior=NULL,komga_prior=NULL,archive_status='OFF',komga_status='OFF',
                draft=NULL,models=NULL,source=NULL,duration_ms=0,timing=NULL,sync_from=NULL
                WHERE gid=? AND status IN ('FAILED','REVIEW','DRAFT','REVOKED')
                AND archive_status NOT IN ('PENDING','RUNNING','FAILED') AND komga_status NOT IN ('PENDING','RUNNING','FAILED')
                """,run,mode,lang,direction,version,algorithm,orientation,gid);
        }
        return db.update("""
            INSERT INTO eh_comic_content(gid,run_id,mode,lang,direction,prompt_version,algorithm_version,orientation,status,original_summary,original_source)
            SELECT gid,?,?,?,?,?,?,?,'QUEUED',summary,summary_source FROM eh_galleries WHERE gid=? AND filename IS NOT NULL
            AND filename<>'' AND NOT EXISTS (SELECT 1 FROM eh_comic_content WHERE gid=?)
            """,run,mode,lang,direction,version,algorithm,orientation,gid,gid);
    }

    /** Only resume the observed failed run. Its immutable evidence remains accessible in history. */
    @org.springframework.transaction.annotation.Transactional
    public int resume(long gid,String run) {
        var rows=db.queryForList("""
                SELECT mode,lang,direction,prompt_version,orientation,algorithm_version FROM eh_comic_content
                WHERE gid=? AND run_id=? AND algorithm_version IN (3,4) AND status='FAILED' FOR UPDATE
                """,gid,run);
        if(rows.isEmpty()) return 0;
        var row=rows.get(0);
        return submit(gid,(String)row.get("mode"),(String)row.get("lang"),(String)row.get("direction"),
                true,Integer.valueOf(row.get("prompt_version").toString()),((Number)row.get("algorithm_version")).intValue(),(String)row.get("orientation"));
    }

    /** 版本不可变；未指定版本时在进入队列前固定当前活动版本。 */
    private String resolvePromptVersion(Integer requested) {
        if (requested == null) return String.valueOf(prompts.active().version());
        if (requested <= 0) throw new IllegalArgumentException("提示词版本不存在");
        return String.valueOf(prompts.require(requested).version());
    }

    public int history(int size,String mode,String lang,String direction) {
        return history(size,mode,lang,direction,null);
    }

    public int history(int size,String mode,String lang,String direction,Integer promptVersion) {
        return history(size,mode,lang,direction,promptVersion,1,"auto");
    }

    public int history(int size,String mode,String lang,String direction,Integer promptVersion,int algorithm,String orientation) {
        String version=resolvePromptVersion(promptVersion);
        Integer fixedVersion=Integer.valueOf(version);
        List<Long> ids=db.queryForList("""
            SELECT g.gid FROM eh_galleries g LEFT JOIN eh_comic_content c ON c.gid=g.gid
            WHERE g.filename<>'' AND g.duplicate_of_gid IS NULL AND c.gid IS NULL ORDER BY g.gid LIMIT ?
            """,Long.class,Math.max(1,Math.min(500,size)));
        int count=0;
        for(long gid:ids) count+=submit(gid,mode,lang,direction,false,fixedVersion,algorithm,orientation);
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
        if ("QUEUED".equals(row.get("status")) && Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM eh_comic_trial WHERE state='RUNNING')",Boolean.class))) return;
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
