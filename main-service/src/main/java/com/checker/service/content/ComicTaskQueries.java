package com.checker.service.content;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** 漫画任务查询及运行资源占用判断。 */
@Service
@RequiredArgsConstructor
public class ComicTaskQueries {
    private final JdbcTemplate db;
    private final ComicBenchmarks benchmarks;

    public List<Map<String, Object>> list(int page, long gid) {
        return db.queryForList("""
            SELECT c.*,g.title,g.summary_source,g.summary AS existing_summary FROM eh_comic_content c
            JOIN eh_galleries g ON g.gid=c.gid WHERE (?=0 OR c.gid=?)
            ORDER BY c.updated_at DESC,c.gid LIMIT 21 OFFSET ?
            """,gid,gid,Math.max(0,page)*20L);
    }

    // 模型安装和对照评测还要等待已排队的任务。
    public boolean analysisBusy() {
        if(benchmarks.busy()) return true;
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM eh_comic_content WHERE status IN ('STARTING','RUNNING','QUEUED'))
                """,Boolean.class));
    }

    public boolean running() {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM eh_comic_content WHERE status IN ('STARTING','RUNNING'))
                """, Boolean.class));
    }

    public boolean hasPage(long gid, int page) {
        return db.queryForObject("SELECT COUNT(*) FROM eh_comic_page_cache WHERE gid=? AND page_no=?",
                Integer.class, gid, page) != 0;
    }
}
