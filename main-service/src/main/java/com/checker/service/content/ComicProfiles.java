package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.util.*;

@Service
@RequiredArgsConstructor
public class ComicProfiles {
    static final String VERSION="comic-v3.1";
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final ComicEvidence ai;

    private static void check(boolean valid) {
        if(!valid) throw new IllegalArgumentException("结构化字段或证据页无效");
    }

    static void validateWindow(JsonNode window,Set<Integer> pages) {
        check(!window.path("summary").asText("").isBlank());
        check(window.path("evidencePages").isArray() && !window.path("evidencePages").isEmpty());
        for(var p:window.path("evidencePages")) check(p.isIntegralNumber() && pages.contains(p.asInt()));
        if(window.has("storyStarts")) {
            check(window.path("storyStarts").isArray());
            for(var start:window.path("storyStarts")) {
                check(start.path("page").isIntegralNumber() && pages.contains(start.path("page").asInt()));
                check(start.path("cue").isTextual() && !start.path("cue").asText().isBlank());
            }
        }
        for(String key:List.of("events","facets","links")) {
            check(window.path(key).isArray());
            for(var item:window.path(key)) {
                var page=item.path("page");
                check(page.isIntegralNumber() && pages.contains(page.asInt()));
                if(key.equals("facets")) check(ComicFeatures.KINDS.contains(item.path("kind").asText()));
                if(key.equals("links")) check(!item.path("source").asText().strip().equals(item.path("target").asText().strip()));
                for(String field:switch(key) {
                    case "events" -> List.of("action");
                    case "facets" -> List.of("value");
                    default -> List.of("source","target","relation");
                }) check(item.path(field).isTextual() && !item.path(field).asText().isBlank());
            }
        }
    }

    private JsonNode parse(String raw) {
        try { return json.readTree(raw); }
        catch(Exception ex) { throw new IllegalStateException("元数据格式错误",ex); }
    }

    void create(long gid,String run,JsonNode story,JsonNode quality,JsonNode caps,int prompt,String mode,Runnable pulse) {
        ComicProgress.phase(pulse,"FEATURES",0,1);
        var features=chapterFeatures(run,story);
        var gallery=db.queryForMap("""
                SELECT g.title,g.original_title,g.rating,g.page_count,g.duplicate_of_gid,COALESCE(g.tags,JSON_ARRAY()) AS tags,
                       v.labels,v.clip_version FROM eh_galleries g
                LEFT JOIN eh_gallery_visual_index v ON g.gid=v.gid AND v.complete=1
                WHERE g.gid=?
                """,gid);
        ObjectNode visual=null;
        if(gallery.get("labels")!=null) {
            visual=json.createObjectNode().put("modelVersion",Objects.toString(gallery.get("clip_version"),""));
            visual.set("labels",parse(gallery.get("labels").toString()));
        }
        var doc=features.finish(parse(gallery.get("tags").toString()),visual);
        doc.put("schemaVersion",VERSION).put("gid",gid).put("runId",run).put("promptVersion",prompt)
            .put("mode",mode).put("title",Objects.toString(gallery.get("title"),""))
            .put("originalTitle",Objects.toString(gallery.get("original_title"),""));
        doc.set("rating",json.valueToTree(gallery.get("rating")));
        doc.set("pageCount",json.valueToTree(gallery.get("page_count")));
        doc.set("duplicateOfGid",json.valueToTree(gallery.get("duplicate_of_gid")));
        var models=doc.putObject("models");
        for(String kind:List.of("llm","vlm","verify","cpu")) {
            var version=caps.path(kind).path("version");
            if(version.isTextual()) models.put(kind,version.asText());
        }
        if(quality instanceof ObjectNode grade) {
            grade.put("facetCount",doc.path("facets").size());
            grade.put("featureCount",doc.path("featureTexts").size());
            if(doc.path("facets").isEmpty()) {
                grade.withArray("warnings").add("没有带原页证据的检索特征，请人工核对");
                grade.put("requiresReview",true);
            }
        }
        if(quality.has("pageStream")) {
            doc.put("algorithmVersion",4);
            models.put("pageStream",caps.path("pageStream").path("version").asText(""));
        }
        doc.set("quality",quality);
        var vectors=embed(doc.path("featureTexts"),caps.path("semantic"),pulse);
        ComicProgress.phase(pulse,"SAVE",0,1);
        db.update("""
                INSERT INTO eh_comic_profile(run_id,gid,schema_version,document,vector_data)
                VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE document=VALUES(document),
                schema_version=VALUES(schema_version),vector_data=VALUES(vector_data)
                """,run,gid,VERSION,doc.toString(),vectors.toString());
    }

    /** Keep partial batches out of the index. A missing embedding model must not discard text evidence. */
    ObjectNode embed(JsonNode texts,JsonNode model,Runnable pulse) {
        var out=json.createObjectNode().put("status","PENDING");
        if(!texts.isObject() || texts.isEmpty()) return out;
        if(!model.path("available").asBoolean() || model.path("version").asText("").isBlank()) return out;
        String version=model.path("version").asText();
        var vectors=json.createObjectNode();
        var items=new ArrayList<Map<String,String>>();
        texts.fields().forEachRemaining(e->items.add(Map.of("id",e.getKey(),"text",e.getValue().asText())));
        int dimension=0;
        for(int start=0;start<items.size();start+=32) {
            ComicProgress.phase(pulse,"VECTORS",start,items.size());
            var batch=items.subList(start,Math.min(start+32,items.size()));
            try {
                var response=ComicProgress.retry(pulse,()->ai.semantic(batch));
                check(response!=null && version.equals(response.path("modelVersion").asText())
                        && response.path("normalized").asBoolean() && response.path("results").isArray());
                int dim=response.path("dimension").asInt();
                check(dim>0 && dim<=8192 && (dimension==0 || dimension==dim));
                dimension=dim;
                var ids=new HashSet<String>();
                batch.forEach(item->ids.add(item.get("id")));
                for(var row:response.path("results")) {
                    String id=row.path("id").asText();
                    var vector=row.path("embedding");
                    check(ids.remove(id) && vector.isArray() && vector.size()==dim);
                    double norm=0;
                    for(var n:vector) {
                        check(n.isNumber() && Double.isFinite(n.asDouble()));
                        norm+=n.asDouble()*n.asDouble();
                    }
                    check(Math.abs(norm-1)<.002);
                    vectors.set(id,vector);
                }
                check(ids.isEmpty());
            } catch(RestClientException | IllegalArgumentException ex) {
                return out.put("status","RETRY").put("modelVersion",version);
            }
        }
        out.put("modelVersion",version).put("status","READY").put("dimension",dimension)
            .put("count",vectors.size()).set("embeddings",vectors);
        return out;
    }

    private ComicFeatures chapterFeatures(String run,JsonNode story) {
        var features=new ComicFeatures(json,story);
        var chapters=db.queryForList("SELECT chapter_no,pages,story FROM eh_comic_chapter WHERE run_id=? ORDER BY chapter_no",run);
        if(chapters.isEmpty()) throw new IllegalArgumentException("缺少分段证据");
        for(var row:chapters) {
            var pages=new ArrayList<Integer>();
            parse(row.get("pages").toString()).forEach(p->pages.add(p.asInt()));
            features.chapter(((Number)row.get("chapter_no")).intValue(),pages,parse(row.get("story").toString()));
        }
        return features;
    }

    /** Explicit run inspection only. Never publish unfinished evidence to the index. */
    private ObjectNode partial(long gid,String run) {
        var runs=db.queryForList("""
                SELECT status FROM eh_comic_content WHERE gid=? AND run_id=? AND algorithm_version IN (3,4)
                    AND status IN ('RUNNING','FAILED','REVIEW')
                UNION ALL SELECT 'HISTORICAL' FROM eh_comic_analysis_run
                    WHERE gid=? AND run_id=? AND algorithm_version IN (3,4) AND status IN ('FAILED','REVIEW')
                """,String.class,gid,run,gid,run);
        if(runs.isEmpty()) throw new IllegalArgumentException("没有可用的结构化元数据");
        var doc=chapterFeatures(run,json.createObjectNode()).finish(json.createArrayNode(),null);
        doc.put("schemaVersion",VERSION).put("gid",gid).put("runId",run)
                .put("status",runs.get(0)).put("partial",true);
        doc.putObject("vectors").put("status","PENDING");
        return doc;
    }

    public ObjectNode read(long gid,String run,boolean includeVectors) {
        // A run id is mandatory for draft inspection. Public index consumers only see the accepted current run.
        var rows=db.queryForList("""
                SELECT p.document,IF(?,p.vector_data,JSON_REMOVE(p.vector_data,'$.embeddings')) AS vector_data,
                       p.created_at,c.status,c.current_summary
                FROM eh_comic_profile p JOIN eh_galleries g ON g.gid=p.gid
                LEFT JOIN eh_comic_content c ON c.gid=p.gid AND c.run_id=p.run_id
                WHERE p.gid=? AND (p.run_id=? OR (? IS NULL AND c.status='ACCEPTED'))
                """,includeVectors,gid,run,run);
        if(rows.isEmpty() && run!=null) return partial(gid,run);
        if(rows.isEmpty()) throw new IllegalArgumentException("没有可用的结构化元数据");
        var row=rows.get(0);
        var doc=(ObjectNode)parse(row.get("document").toString());
        var vectors=(ObjectNode)parse(row.get("vector_data").toString());
        if(!includeVectors) vectors.remove("embeddings");
        doc.set("vectors",vectors);
        doc.put("createdAt",row.get("created_at").toString());
        doc.put("status",Objects.toString(row.get("status"),"HISTORICAL"));
        if("ACCEPTED".equals(row.get("status"))) {
            doc.put("generatedSummary",doc.path("summary").asText());
            doc.put("summary",Objects.toString(row.get("current_summary"),""));
            doc.put("manuallyEdited",!doc.path("generatedSummary").equals(doc.path("summary")));
        }
        return doc;
    }

    public ObjectNode rebuild(long gid,String run) {
        var doc=read(gid,run,false);
        if(!Set.of("DRAFT","ACCEPTED").contains(doc.path("status").asText()))
            throw new IllegalArgumentException("仅能重建当前草稿或已采纳版本的向量");
        var vectors=embed(doc.path("featureTexts"),ai.capabilities().path("semantic"),()->{});
        if(!"READY".equals(vectors.path("status").asText()))
            throw new IllegalArgumentException("语义模型未就绪或返回的向量无效，保留原向量");
        return vectors;
    }

    public List<Map<String,Object>> changes(long after,int size) {
        if(after<0 || size<1 || size>500) throw new IllegalArgumentException("增量游标或数量错误");
        return db.queryForList("""
                SELECT revision,gid,run_id AS runId,operation,changed_at AS changedAt
                FROM eh_comic_profile_change WHERE revision>? ORDER BY revision LIMIT ?
                """,after,size);
    }

    // Caller holds the job lock in the same transaction as acceptance, revocation or vector refresh.
    static void changed(JdbcTemplate db,long gid,String run,boolean undo) {
        db.update("UPDATE eh_comic_revision SET revision=revision+1 WHERE id=1");
        db.update("""
                INSERT INTO eh_comic_profile_change(revision,gid,run_id,operation)
                SELECT revision,?,?,? FROM eh_comic_revision WHERE id=1
                """,gid,run,undo?"DELETE":"UPSERT");
    }
}
