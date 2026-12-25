package com.checker.service.content;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@RequiredArgsConstructor
public class ComicPages {
    private final JdbcTemplate db;
    private final ComicQueue queue;
    private final ObjectMapper json;

    ObjectNode prepare(long gid,int number,JsonNode text,boolean degraded,String direction) {
        var page=json.createObjectNode().put("pageNumber",number).put("degraded",degraded || text.hasNonNull("fallbackReason"))
                .put("direction",text.path("direction").asText(direction))
                .put("truncated",text.path("truncated").asBoolean())
                .put("modelVersion",text.path("modelVersion").asText())
                .put("elapsedMs",text.path("elapsedMs").asLong());
        for (String field:List.of("backend","pipeline","workerVersion","fallbackReason","detectionMs"))
            if(text.hasNonNull(field)) page.set(field,text.get(field));
        page.set("regions",text.path("regions").isArray()?text.path("regions"):json.createArrayNode());
        String key=text.path("evidenceKey").asText("");
        page.put("evidenceKey",key);
        Map<String,String> edits=new HashMap<>();
        if(!key.isBlank()) db.queryForList("""
                SELECT block_id,corrected FROM eh_comic_correction WHERE gid=? AND page_no=? AND evidence_key=?
                """,gid,number,key).forEach(edit->edits.put((String)edit.get("block_id"),(String)edit.get("corrected")));
        if(text.path("qrBoxes").isArray()) page.set("qrBoxes",text.get("qrBoxes"));
        if("1".equals(edits.get(ComicPurity.PAGE_OVERRIDE))) page.put("manualInclude",true);
        if("-1".equals(edits.get(ComicPurity.PAGE_OVERRIDE))) page.put("manualExclude",true);
        var blocks=page.putArray("blocks");
        for(var node:text.path("blocks")) {
            if(!(node instanceof ObjectNode original)) continue;
            var line=original.deepCopy();
            if(degraded) {
                double score=line.path("confidence").asDouble();
                line.put("id","f"+blocks.size()).put("score",score).put("order",blocks.size()+1)
                        .put("accepted",score>=.45).put("review",score<.65);
            }
            String edit=edits.get(line.path("id").asText());
            if(edit!=null) line.put("original",line.path("text").asText()).put("text",edit)
                    .put("manual",true).put("accepted",!edit.isBlank()).put("review",false);
            blocks.add(line);
        }
        return page;
    }

    private static String digest(byte[] image,String suffix) {
        try {
            var hash=java.security.MessageDigest.getInstance("SHA-256");
            hash.update(image);
            return HexFormat.of().formatHex(hash.digest(suffix.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String anchor(JsonNode b) {
        if(b.path("box").size()!=4) return "";
        String value=b.path("original").asText(b.path("text").asText(""));
        return "@b"+digest(new byte[0],b.get("box")+"\n"+value).substring(0,36);
    }

    // Use the actual image, not the model, analysis mode, page number alone or a fuzzy hash.
    void restore(long gid,int n,ObjectNode page,byte[] jpeg) {
        String identity=digest(jpeg,"|page-use-v1");
        page.put("pageKey",identity);
        var saved=new HashMap<String,String>();
        db.queryForList("SELECT block_id,corrected FROM eh_comic_correction WHERE gid=? AND page_no=? AND evidence_key=?",
                gid,n,identity).forEach(row->saved.put((String)row.get("block_id"),(String)row.get("corrected")));
        // Recover old corrections only when the exact legacy cache digest can be reproduced.
        var legacy=db.queryForList("""
                SELECT c.block_id,c.corrected,c.evidence_key,r.mode,r.options->>'$.lang' AS lang,
                  r.options->>'$.direction' AS dir,r.options->>'$.orientation' AS orientation,
                  l.detail->>'$.modelVersion' AS version,l.detail
                FROM eh_comic_correction c JOIN eh_comic_page_layout l
                ON l.gid=c.gid AND l.page_no=c.page_no AND l.evidence_key=c.evidence_key
                JOIN eh_comic_analysis_run r ON r.gid=l.gid AND r.run_id=l.run_id
                WHERE c.gid=? AND c.page_no=? AND c.evidence_key<>? ORDER BY r.created_at DESC
                """,gid,n,identity);
        for(var row:legacy) {
            String id=row.get("block_id").toString();
            String suffix="jpeg2200-v1|"+row.get("lang")+"|"+row.get("dir")+"|"+row.get("version")+"|"
                    +row.get("orientation")+"/"+row.get("mode");
            if(!digest(jpeg,suffix).equals(row.get("evidence_key"))) continue;
            String value=(String)row.get("corrected");
            if(ComicPurity.PAGE_OVERRIDE.equals(id)) saved.putIfAbsent(id,value);
            else try {
                for(var b:json.readTree(row.get("detail").toString()).path("blocks"))
                    if(id.equals(b.path("id").asText()) && !anchor(b).isEmpty()) saved.putIfAbsent(anchor(b),value);
            } catch(java.io.IOException ignored) { page.put("unmatchedEdit",true); }
        }
        String decision=saved.remove(ComicPurity.PAGE_OVERRIDE);
        if(decision!=null) {
            page.remove(List.of("manualInclude","manualExclude"));
            if("1".equals(decision)) page.put("manualInclude",true);
            if("-1".equals(decision)) page.put("manualExclude",true);
            page.put("pageDecisionRestored",true);
        }
        for(var b:page.path("blocks")) {
            String value=saved.remove(anchor(b));
            if(value!=null && b instanceof ObjectNode line) {
                if(!line.has("original")) line.put("original",line.path("text").asText());
                line.put("text",value).put("manual",true).put("accepted",!value.isBlank()).put("review",false);
            }
        }
        if(!saved.isEmpty()) page.put("unmatchedEdit",true);
    }

    static String dialogue(JsonNode page) {
        if(page.has("ocrLayers")) return ComicOcrLayers.lines(page);
        var lines=new ArrayList<String>();
        String previous="";
        for(var line:page.path("blocks")) {
            if(!line.path("accepted").asBoolean() || ("sfx".equals(line.path("kind").asText()) && !line.path("manual").asBoolean())) continue;
            String group=line.path("panelId").asText("-")+"/"+line.path("bubbleId").asText("-");
            String text=line.path("text").asText("").strip();
            if(text.isBlank()) continue;
            lines.add((previous.equals(group) ? "" : "["+group+"] ")+(line.path("review").asBoolean()?"[存疑] ":"")+text);
            previous=group;
        }
        return String.join("\n",lines);
    }

    void save(long gid,String run,int n,ObjectNode page,String scene) {
        if(!scene.isEmpty()) page.put("scene",scene);
        db.update("""
                INSERT INTO eh_comic_page_layout(run_id,gid,page_no,evidence_key,detail) VALUES(?,?,?,?,?)
                ON DUPLICATE KEY UPDATE evidence_key=VALUES(evidence_key),detail=VALUES(detail)
                """,run,gid,n,page.path("evidenceKey").asText(),page.toString());
    }

    public Map<String,Object> overview(long gid,String run) {
        var pages=db.queryForList("""
                SELECT page_no FROM eh_comic_page_layout WHERE gid=? AND run_id=? ORDER BY page_no
                """,Integer.class,gid,run);
        var chapters=db.queryForList("""
                SELECT chapter_no,pages,story FROM eh_comic_chapter WHERE run_id=?
                AND (EXISTS(SELECT 1 FROM eh_comic_content WHERE gid=? AND run_id=?)
                OR EXISTS(SELECT 1 FROM eh_comic_analysis_run WHERE gid=? AND run_id=?)) ORDER BY chapter_no
                """,run,gid,run,gid,run);
        var history=db.queryForList("""
                SELECT run_id,algorithm_version,prompt_version,mode,status,created_at,draft,quality
                FROM eh_comic_analysis_run WHERE gid=? ORDER BY created_at DESC LIMIT 20
                """,gid);
        var roles=db.queryForList("""
                SELECT page_no,included,role_json AS assessment FROM eh_comic_v4_evidence
                WHERE gid=? AND run_id=? ORDER BY page_no
                """,gid,run);
        return Map.of("pages",pages,"chapters",chapters,"history",history,"roles",roles);
    }

    public JsonNode detail(long gid,String run,int page) {
        var result=db.queryForList("SELECT detail FROM eh_comic_page_layout WHERE gid=? AND run_id=? AND page_no=?",
                String.class,gid,run,page);
        if(result.isEmpty()) throw new IllegalArgumentException("页面证据不存在");
        try { return json.readTree(result.get(0)); }
        catch(java.io.IOException bad) { throw new IllegalStateException("页面证据损坏"); }
    }

    public record Correction(String runId,int page,Map<String,String> changes) {}

    @Transactional
    public int correct(long gid, Correction request) {
        if(request.changes()==null || request.changes().isEmpty() || request.changes().size()>140)
            throw new IllegalArgumentException("请选择需要更正的文字");
        var rows=db.queryForList("""
                SELECT * FROM eh_comic_content WHERE gid=? AND run_id=? AND algorithm_version IN (2,3,4)
                AND status IN ('DRAFT','REVIEW','FAILED') FOR UPDATE
                """,gid,request.runId());
        if(rows.isEmpty()) throw new IllegalArgumentException("任务已变化，请刷新");
        var row=rows.get(0);
        var page=detail(gid,request.runId(),request.page());
        String key=page.path("evidenceKey").asText("");
        var ids=new HashSet<String>();
        page.path("blocks").forEach(line->ids.add(line.path("id").asText()));
        request.changes().forEach((id,text)->{
            if(ComicPurity.PAGE_OVERRIDE.equals(id) && "3".equals(row.get("algorithm_version").toString())
                    && (("1".equals(text) && (page.path("nonStory").asBoolean() || !page.path("qrBoxes").isEmpty()))
                        || ("0".equals(text) && page.path("manualInclude").asBoolean())))
                ids.add(id);
            if(ComicPurity.PAGE_OVERRIDE.equals(id) && "4".equals(row.get("algorithm_version").toString())
                    && text!=null && Set.of("0","1","-1").contains(text)) ids.add(id);
            if(key.isBlank() || !ids.contains(id) || text==null || text.length()>1000)
                throw new IllegalArgumentException("区域或更正文字无效");
            db.update("""
                INSERT INTO eh_comic_correction(gid,page_no,evidence_key,block_id,corrected) VALUES(?,?,?,?,?)
                ON DUPLICATE KEY UPDATE corrected=VALUES(corrected)
                """,gid,request.page(),key,id,text.strip());
            String pageKey=page.path("pageKey").asText("");
            if(!pageKey.isEmpty()) {
                String stable=ComicPurity.PAGE_OVERRIDE.equals(id)?id:"";
                for(var b:page.path("blocks")) if(id.equals(b.path("id").asText())) stable=anchor(b);
                if(!stable.isEmpty()) db.update("""
                        INSERT INTO eh_comic_correction(gid,page_no,evidence_key,block_id,corrected) VALUES(?,?,?,?,?)
                        ON DUPLICATE KEY UPDATE corrected=VALUES(corrected)
                        """,gid,request.page(),pageKey,stable,text.strip());
            }
        });
        int changed=queue.submit(gid,(String)row.get("mode"),(String)row.get("lang"),(String)row.get("direction"),
                true,Integer.valueOf(row.get("prompt_version").toString()),((Number)row.get("algorithm_version")).intValue(),(String)row.get("orientation"));
        if(changed!=1) throw new IllegalArgumentException("当前任务无法重新分析");
        return changed;
    }
}
