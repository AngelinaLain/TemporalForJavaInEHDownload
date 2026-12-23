package com.checker.service.content;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** One timer per running book. Only the activity owner writes progress and handles cancellation. */
@Slf4j
final class ComicProgress implements Runnable,AutoCloseable {
    private final JdbcTemplate db;
    private final long gid;
    private final String runId;
    private final Runnable heartbeat;
    private final ScheduledExecutorService timer;
    private volatile RuntimeException cancelled;
    private String stage="PREPARE";
    private int done,total,attempt=1;

    ComicProgress(JdbcTemplate db,long gid,String runId,Runnable heartbeat,long intervalMillis) {
        this.db=db;
        this.gid=gid;
        this.runId=runId;
        this.heartbeat=heartbeat;
        timer=Executors.newSingleThreadScheduledExecutor(r->{
            Thread t=new Thread(r,"comic-heartbeat-"+gid);
            t.setDaemon(true);
            return t;
        });
        timer.scheduleWithFixedDelay(()->{
            try { run(); }
            catch(RuntimeException stopped) { cancelled=stopped; }
        },intervalMillis,intervalMillis,TimeUnit.MILLISECONDS);
    }

    @Override public synchronized void run() {
        if(cancelled!=null) throw cancelled;
        heartbeat.run();
    }

    @Override public void close() { timer.shutdownNow(); }

    static void phase(Runnable pulse,String name,int done,int total) {
        if(pulse instanceof ComicProgress p) p.update(name,done,total,1);
    }

    private void update(String name,int current,int count,int n) {
        run();
        if(!stage.equals(name)) log.info("漫画分析 gid={} run={} stage={}",gid,runId,name);
        stage=name;
        done=current;
        total=count;
        attempt=n;
        db.update("""
            UPDATE eh_comic_content SET stage=?,stage_done=?,stage_total=?,stage_attempt=?
            WHERE gid=? AND run_id=? AND status='RUNNING'
            """,stage,done,total,attempt,gid,runId);
    }

    static String reason(Throwable e) {
        if(e instanceof RestClientResponseException response) return "HTTP "+response.getStatusCode().value();
        if(e instanceof ResourceAccessException) return "连接或读取超时";
        return e.getClass().getSimpleName();
    }

    static <T> T retry(Runnable pulse,Supplier<T> call) {
        return retry(pulse,call,Thread::sleep);
    }

    interface Delay { void sleep(long ms) throws InterruptedException; }

    static <T> T retry(Runnable pulse,Supplier<T> call,Delay delay) {
        for(int n=1; ;n++) {
            if(pulse instanceof ComicProgress p && p.attempt!=n) p.update(p.stage,p.done,p.total,n);
            pulse.run();
            try {
                T result=call.get();
                pulse.run();
                return result;
            } catch(RestClientException ex) {
                boolean temporary=ex instanceof ResourceAccessException ||
                    (ex instanceof RestClientResponseException response &&
                        Set.of(502,503,504).contains(response.getStatusCode().value()));
                if(!temporary || n>=3) throw ex;
                if(pulse instanceof ComicProgress p) {
                    log.warn("漫画分析 gid={} run={} stage={} progress={}/{} failure={} retry={}/2",
                        p.gid,p.runId,p.stage,p.done,p.total,reason(ex),n);
                }
                try { delay.sleep(n==1?2000:5000); }
                catch(InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("漫画分析已中断",interrupted);
                }
            }
        }
    }
}
