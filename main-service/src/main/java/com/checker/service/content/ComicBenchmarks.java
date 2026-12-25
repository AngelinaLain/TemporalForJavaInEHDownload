package com.checker.service.content;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@RequiredArgsConstructor
@Slf4j
public class ComicBenchmarks {
    public record Target(long gid,int page) {}
    public record Plan(String label,List<Target> targets,List<String> models,String reuse) {}
    public record Review(int rating,String note) {}
    record Frozen(long gid,int page,ComicComparison.Sample evidence) {}
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ComicComparison comparison;
    private final ComicEvidence ai;
    private final AtomicBoolean working=new AtomicBoolean();
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{
        var thread=new Thread(r,"comic-benchmark");
        thread.setDaemon(true);
        return thread;
    });

    @PreDestroy
    void close() { worker.shutdownNow(); }

    public boolean busy() {
        return exists("SELECT EXISTS(SELECT 1 FROM eh_comic_trial WHERE state IN ('QUEUED','RUNNING'))");
    }

    private boolean exists(String sql) { return Boolean.TRUE.equals(db.queryForObject(sql,Boolean.class)); }

    private String encode(Object data) {
        try { return json.writeValueAsString(data); }
        catch(java.io.IOException invalid) { throw new IllegalStateException(invalid); }
    }

    private JsonNode parse(String value) {
        try { return json.readTree(value); }
        catch(java.io.IOException invalid) { throw new IllegalStateException(invalid); }
    }

    private String insert(String name,String judge,List<Frozen> cases) {
        var id=UUID.randomUUID().toString();
        db.update("INSERT INTO eh_comic_benchmark(id,label,judge,samples) VALUES(?,?,?,?)",
                id,name,judge,encode(cases));
        return id;
    }

    private JsonNode samples(String id) {
        var rows=db.queryForList("SELECT samples FROM eh_comic_benchmark WHERE id=?",String.class,id);
        if(rows.isEmpty()) throw new IllegalArgumentException("找不到固定测试集");
        return parse(rows.get(0));
    }

    @Transactional
    public String create(Plan plan) {
        if(plan.label==null || plan.label.isBlank() || plan.label.length()>80 ||
                plan.models==null || plan.models.size()<2 || plan.models.size()>3 ||
                new HashSet<>(plan.models).size()!=plan.models.size())
            throw new IllegalArgumentException("请填写批次名并选择两个或三个不同模型");
        var cases=new ArrayList<Frozen>();
        if(plan.reuse!=null && !plan.reuse.isBlank()) {
            for(var entry:samples(plan.reuse)) cases.add(json.convertValue(entry,Frozen.class));
        } else {
            if(plan.targets==null || plan.targets.isEmpty() || plan.targets.size()>12 ||
                    new HashSet<>(plan.targets).size()!=plan.targets.size())
                throw new IllegalArgumentException("请提供 1 至 12 组不重复的画廊和起始页");
            for(var t:plan.targets) {
                if(t==null) throw new IllegalArgumentException("缺少画廊编号");
                var req=new ComicComparison.Request(t.gid,t.page,plan.models.get(0),null,null);
                cases.add(new Frozen(t.gid,t.page,comparison.prepare(req)));
            }
        }
        var caps=ai.capabilities();
        String judge=caps.at("/verify/version").asText("");
        if(judge.isBlank() || !"sample-2".equals(caps.path("comparisonVersion").asText()))
            throw new IllegalArgumentException("请确认 V4.7 评测和核验模型可用");
        var available=new HashSet<String>();
        for(var m:ai.runtime(null).at("/story/choices")) available.add(m.path("id").asText(""));
        if(!available.containsAll(plan.models)) throw new IllegalArgumentException("候选模型已变化，请刷新模型列表");
        String id=insert(plan.label.strip(),judge,cases);
        for(int i=0;i<cases.size();i++) for(String model:plan.models)
            db.update("INSERT INTO eh_comic_trial(batch_id,sample_no,model) VALUES(?,?,?)",id,i,model);
        return id;
    }

    @Transactional
    public ObjectNode single(ComicComparison.Request req) {
        var evidence=comparison.prepare(req);
        var result=comparison.execute(req,evidence);
        var id=insert("单次对照 "+req.gid(),result.path("judge").asText(),List.of(new Frozen(req.gid(),req.page(),evidence)));
        result.put("batchId",id);
        db.update("""
                INSERT INTO eh_comic_trial(batch_id,sample_no,model,state,result,finished_at)
                VALUES(?,0,?,'DONE',?,NOW(3))
                """,id,req.model(),encode(result));
        return result;
    }

    public List<Map<String,Object>> list(int offset) {
        return db.queryForList("""
                SELECT b.id,b.label,b.judge,b.created_at AS created,COUNT(*) AS total,
                    SUM(t.state IN ('QUEUED','RUNNING')) AS pending
                FROM eh_comic_benchmark b JOIN eh_comic_trial t ON t.batch_id=b.id
                GROUP BY b.id ORDER BY b.created_at DESC,b.id LIMIT 50 OFFSET ?
                """,Math.max(0,offset));
    }

    public ObjectNode detail(String id) {
        var out=json.createObjectNode().put("id",id);
        out.set("samples",samples(id));
        var trials=out.putArray("trials");
        db.query("""
                SELECT id,sample_no,model,state,error,rating,note,result,started_at,finished_at,reviewed_at
                FROM eh_comic_trial WHERE batch_id=? ORDER BY id
                """,rs->{
            var item=trials.addObject().put("id",rs.getLong(1)).put("sample",rs.getInt(2))
                    .put("model",rs.getString(3)).put("state",rs.getString(4)).put("error",rs.getString(5))
                    .put("rating",rs.getInt(6)).put("note",rs.getString(7)).put("started",rs.getString(9))
                    .put("finished",rs.getString(10)).put("reviewed",rs.getString(11));
            if(rs.getString(8)!=null) item.set("result",parse(rs.getString(8)));
        },id);
        return out;
    }

    public int cancel(String id) {
        return db.update("""
                UPDATE eh_comic_trial SET state='CANCELLED',finished_at=NOW(3)
                WHERE batch_id=? AND state='QUEUED'
                """,id);
    }

    public boolean review(String id,long trial,Review data) {
        if(data.rating<1 || data.rating>5 || data.note!=null && data.note.length()>1000) return false;
        return db.update("""
                UPDATE eh_comic_trial SET rating=?,note=?,reviewed_at=NOW(3)
                WHERE id=? AND batch_id=? AND state='DONE'
                """,data.rating,data.note,trial,id)==1;
    }

    @Scheduled(fixedDelay=5000,initialDelay=30000)
    public void dispatch() {
        if(!working.compareAndSet(false,true)) return;
        worker.execute(()->{
            try { next(); }
            catch(RuntimeException failure) { log.warn("评测调度异常 {}",failure.getClass().getSimpleName()); }
            finally { working.set(false); }
        });
    }

    void next() {
        db.update("""
                UPDATE eh_comic_trial SET state='FAILED',error='执行中断，请复用测试集重试',finished_at=NOW(3)
                WHERE state='RUNNING' AND started_at<NOW()-INTERVAL 15 MINUTE
                """);
        if(exists("SELECT EXISTS(SELECT 1 FROM eh_comic_trial WHERE state='RUNNING')")) return;
        var rows=db.queryForList("""
                SELECT t.id,t.batch_id,t.model,t.sample_no,b.judge FROM eh_comic_trial t
                JOIN eh_comic_benchmark b ON b.id=t.batch_id
                WHERE t.state='QUEUED' ORDER BY t.id LIMIT 1
                """);
        if(rows.isEmpty()) return;
        var row=rows.get(0);
        long id=((Number)row.get("id")).longValue();
        if(db.update("""
                UPDATE eh_comic_trial SET state='RUNNING',started_at=NOW(3) WHERE id=? AND state='QUEUED'
                AND NOT EXISTS(SELECT 1 FROM eh_comic_content WHERE status IN ('STARTING','RUNNING','QUEUED'))
                """,id)!=1) return;
        try {
            var frozen=json.convertValue(samples((String)row.get("batch_id")).get(
                    ((Number)row.get("sample_no")).intValue()),Frozen.class);
            var req=new ComicComparison.Request(frozen.gid,frozen.page,(String)row.get("model"),
                    frozen.evidence.fingerprint(),(String)row.get("judge"));
            var result=comparison.execute(req,frozen.evidence);
            if(!"v4.7".equals(result.path("version").asText())) throw new IllegalArgumentException("评测版本变化");
            db.update("""
                    UPDATE eh_comic_trial SET state='DONE',result=?,finished_at=NOW(3)
                    WHERE id=? AND state='RUNNING'
                    """,encode(result),id);
        } catch(RuntimeException failure) {
            log.warn("评测 {} 未完成 {}",id,failure.getClass().getSimpleName());
            db.update("""
                    UPDATE eh_comic_trial SET state='FAILED',error=?,finished_at=NOW(3)
                    WHERE id=? AND state='RUNNING'
                    """,failure instanceof IllegalArgumentException?"核验配置或版本变化":"节点请求或保存失败，请检查服务",id);
        }
    }
}
