package com.checker.service.content;

import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.dedupe.VectorSimilarity;
import com.checker.service.activity.archive.ComicContentActivity;
import com.checker.service.dedupe.VisualFingerprintService;
import com.checker.service.dedupe.VisualIndexService;
import com.checker.shared.Constants;
import com.fasterxml.jackson.databind.*;
import io.temporal.activity.Activity;
import io.temporal.client.ActivityCompletionException;
import io.temporal.spring.boot.ActivityImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

import java.util.*;
import java.util.zip.ZipEntry;

@Component
@ActivityImpl(taskQueues=Constants.TASK_QUEUE)
@RequiredArgsConstructor
public class ComicAnalysis implements ComicContentActivity {
    private final JdbcTemplate db;
    private final EhGalleriesMapper galleries;
    private final ComicArchive archive;
    private final ComicEvidence evidence;
    private final VisualFingerprintService hashes;
    private final VisualIndexService indexes;
    private final ComicPromptService prompts;
    private final ObjectMapper json;

    static List<Integer> sample(int size,int limit) {
        int count=Math.min(size,limit);
        var result=new ArrayList<Integer>();
        for(int i=0;i<count;i++) result.add(1+(int)Math.round((size-1.0)*i/Math.max(1,count-1)));
        return result;
    }

    static String dialogue(JsonNode ocr, JsonNode layout) {
        var blocks=new ArrayList<JsonNode>();
        ocr.path("blocks").forEach(blocks::add);
        var lines=new ArrayList<String>();
        for (var region:layout.path("regions")) {
            if ("panel".equals(region.path("kind").asText())) continue;
            var bounds=region.path("box");
            var texts=new ArrayList<String>();
            blocks.removeIf(block->{
                var b=block.path("box");
                double x=(b.path(0).asDouble()+b.path(2).asDouble())/2;
                double y=(b.path(1).asDouble()+b.path(3).asDouble())/2;
                if(x<bounds.path(0).asDouble() || x>bounds.path(2).asDouble()
                        || y<bounds.path(1).asDouble() || y>bounds.path(3).asDouble()) return false;
                texts.add(block.path("text").asText());
                return true;
            });
            if (!texts.isEmpty()) lines.add(region.path("kind").asText()+" "+String.join(" ",texts));
        }
        blocks.forEach(b->lines.add(b.path("text").asText()));
        return String.join("\n",lines).strip();
    }

    private Set<Integer> keyframes(long gid,List<ZipEntry> pages,List<Integer> selected,int limit) {
        var v2=hashes.find(gid);
        var vectors=indexes.vectors(gid,v2);
        var labels=json.valueToTree(indexes.summary(gid).get("labels"));
        Set<Integer> extra=new HashSet<>();
        for (String label:List.of("广告或招募","空白页","制作人员页"))
            labels.path(label).forEach(n->extra.add(n.asInt()-1));
        Map<String,Integer> indices=new HashMap<>();
        v2.forEach(p->indices.put(p.getPageName(),p.getPageIndex()));
        var candidates=new ArrayList<Integer>();
        var used=new ArrayList<float[]>();
        for (int n:selected) {
            Integer i=indices.get(pages.get(n-1).getName());
            if (i!=null && extra.contains(i)) continue;
            float[] vector=vectors==null || i==null ? null : vectors.pages().get(i);
            if (vector!=null && used.stream().anyMatch(x->VectorSimilarity.cosine(x,vector)>.985)) continue;
            if (vector!=null) used.add(vector);
            candidates.add(n);
        }
        var keys=new HashSet<Integer>();
        for(int n:sample(candidates.size(),limit)) keys.add(candidates.get(n-1));
        return keys;
    }

    private static String limit(String text,int max) {
        return text.codePointCount(0,text.length())<=max ? text : text.substring(0,text.offsetByCodePoints(0,max));
    }

    @Override public void generateComicDraft(long gid,String runId) {
        if(db.update("""
            UPDATE eh_comic_content SET status='RUNNING',processed=0 WHERE gid=? AND run_id=?
            AND status IN ('RUNNING','STARTING')
            """,gid,runId)==0) return;
        var ctx=Activity.getExecutionContext();
        Runnable pulse=()->ctx.heartbeat(gid);
        long start=System.currentTimeMillis();
        Map<String,Long> times=new TreeMap<>();
        Set<Integer> failures=new TreeSet<>();
        String error="归档读取失败";
        try {
            var row=db.queryForMap("SELECT * FROM eh_comic_content WHERE gid=?",gid);
            String mode=(String)row.get("mode"), lang=(String)row.get("lang"), dir=(String)row.get("direction");
            boolean fast="FAST".equals(mode), deep="DEEP".equals(mode);
            error="提示词版本不存在，请重新分析";
            var prompt=promptOf(row);
            error="内网模型未就绪，请检查 /v1/info";
            var caps=evidence.capabilities();
            boolean vision=caps.path("vlm").path("available").asBoolean();
            boolean ocr=caps.path("ocr").path("available").asBoolean();
            if(!vision && !ocr) throw new IllegalStateException();
            var parts=new ArrayList<ComicEvidence.Part>();
            Set<String> sources=new TreeSet<>();
            error="归档读取或页面分析失败";
            archive.withBook(galleries.selectById(gid),pulse,(file,zip,pages)->{
                times.put("archive",System.currentTimeMillis()-start);
                var selected=sample(pages.size(),fast ? 24 : pages.size());
                int budget=fast ? 6 : deep ? Math.max(16,pages.size()/3) : 12;
                var keys=keyframes(gid,pages,selected,budget);
                int processed=0, extras=0;
                db.update("UPDATE eh_comic_content SET total=?,models=? WHERE gid=?",selected.size(),caps.toString(),gid);
                for(int n:selected) {
                    pulse.run();
                    try {
                        byte[] img=ComicArchive.jpeg(zip,pages.get(n-1));
                        JsonNode text=json.createObjectNode(), layout=json.createObjectNode();
                        if(ocr) text=page(gid,n,"ocr",img,lang,dir,caps,"",null,null,times,failures,pulse);
                        if(deep && vision && !text.path("blocks").isEmpty())
                            layout=page(gid,n,"layout",img,lang,dir,caps,"",prompt.version(),prompt.layout(),times,failures,pulse);
                        String words=dialogue(text,layout);
                        if(!words.isBlank()) sources.add("OCR");
                        String scene="";
                        var blocks=text.path("blocks");
                        double score=0;
                        for(var block:blocks) score+=block.path("confidence").asDouble();
                        boolean weak=words.length()<8 || score<0.6*blocks.size();
                        if(vision && (keys.contains(n) || (weak && extras++<budget/2))) {
                            var desc=page(gid,n,"vision",img,lang,dir,caps,limit(words,3000),prompt.version(),prompt.vision(),times,failures,pulse);
                            if(desc.has("events") && (!desc.path("events").isEmpty() || !desc.path("scene").asText("").isBlank())) {
                                scene=desc.toString();
                                sources.add("VLM");
                            }
                        }
                        if(!scene.isEmpty() || !words.isEmpty()) parts.add(new ComicEvidence.Part(
                                List.of(n),limit(words,1350)+"\n"+limit(scene,950)));
                    } catch (ActivityCompletionException cancel) { throw cancel; }
                    catch (java.io.IOException | IllegalArgumentException badPage) { failures.add(n); }
                    db.update("UPDATE eh_comic_content SET processed=?,failures=? WHERE gid=? AND run_id=?",
                            ++processed,json.writeValueAsString(failures),gid,runId);
                }
                return true;
            });
            error="正文证据不足，请人工确认";
            if(parts.isEmpty()) throw new IllegalArgumentException();
            error="本地摘要模型不可用，页面缓存已保留";
            if(!caps.path("llm").path("available").asBoolean()) throw new IllegalStateException();
            long merge=System.currentTimeMillis();
            var story=evidence.summarize(parts,String.valueOf(prompt.version()),prompt.segment(),prompt.finalPrompt(),pulse);
            times.put("summary",System.currentTimeMillis()-merge);
            db.update("""
                UPDATE eh_comic_content SET draft=?,source=?,status='DRAFT',duration_ms=?,timing=?,last_error=?
                WHERE gid=? AND run_id=?
                """,story.toString(),String.join("+",sources),System.currentTimeMillis()-start,
                json.writeValueAsString(times),failures.isEmpty()?null:"部分页面失败，建议重试或核对证据",gid,runId);
        } catch (ActivityCompletionException cancel) { throw cancel; }
        catch(Exception failure) {
            boolean review=failure instanceof IllegalArgumentException ||
                    (failure instanceof RestClientResponseException r && r.getStatusCode().value()==422);
            db.update("UPDATE eh_comic_content SET status=?,last_error=?,duration_ms=? WHERE gid=? AND run_id=?",
                    review?"REVIEW":"FAILED",review?"正文证据不足，请人工确认":error,System.currentTimeMillis()-start,gid,runId);
        }
    }

    private ComicPromptService.PromptSet promptOf(Map<String,Object> row) {
        try {
            return prompts.require(Integer.parseInt(String.valueOf(row.get("prompt_version"))));
        } catch (RuntimeException missing) {
            throw new IllegalStateException("提示词版本不存在，请重新分析", missing);
        }
    }

    private JsonNode page(long gid,int page,String kind,byte[] image,String lang,String dir,JsonNode caps,
                          String context,Integer promptVersion,String taskPrompt,Map<String,Long> times,
                          Set<Integer> failed,Runnable pulse) throws Exception {
        pulse.run();
        long start=System.currentTimeMillis();
        String version=caps.path("ocr".equals(kind)?"ocr":"vlm").path("version").asText();
        try { return evidence.page(gid,page,kind,image,lang,dir,version,context,promptVersion,taskPrompt); }
        catch (org.springframework.web.client.RestClientException | IllegalStateException failure) {
            failed.add(page);
            return json.createObjectNode();
        } finally { times.merge(kind,System.currentTimeMillis()-start,Long::sum); }
    }
}
