package com.checker.service.content;

import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.dedupe.VectorSimilarity;
import com.checker.service.activity.archive.ComicContentActivity;
import com.checker.service.dedupe.VisualFingerprintService;
import com.checker.service.dedupe.VisualIndexService;
import com.checker.shared.Constants;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.temporal.activity.Activity;
import io.temporal.client.ActivityCompletionException;
import io.temporal.spring.boot.ActivityImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

import java.util.*;
import java.util.zip.ZipEntry;

@lombok.extern.slf4j.Slf4j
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
    private final ComicPages details;
    private final ComicNarrative narrative;
    private final ComicProfiles profiles;
    private final ComicPageRoles roles;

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

    private Set<Integer> keyframes(long gid,List<ZipEntry> pages,List<Integer> selected,int limit,Set<Integer> excluded,boolean v4) {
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
            if (i!=null && extra.contains(i)) { excluded.add(n); if(!v4) continue; }
            float[] vector=vectors==null || i==null ? null : vectors.pages().get(i);
            if (vector!=null && used.stream().anyMatch(x->VectorSimilarity.cosine(x,vector)>.985)) continue;
            if (vector!=null) used.add(vector);
            candidates.add(n);
        }
        var keys=new HashSet<Integer>();
        for(int n:sample(candidates.size(),limit)) keys.add(candidates.get(n-1));
        return keys;
    }

    static String limit(String text,int max) {
        return text.codePointCount(0,text.length())<=max ? text : text.substring(0,text.offsetByCodePoints(0,max));
    }

    @Override public void generateComicDraft(long gid,String runId) {
        if(db.update("""
            UPDATE eh_comic_content SET status='RUNNING',processed=0,
                stage='PREPARE',stage_done=0,stage_total=0,stage_attempt=1 WHERE gid=? AND run_id=?
            AND status IN ('RUNNING','STARTING')
            """,gid,runId)==0) return;
        var ctx=Activity.getExecutionContext();
        long start=System.currentTimeMillis();
        Map<String,Long> times=new TreeMap<>();
        Set<Integer> failures=new TreeSet<>();
        String error="归档读取失败";
        try(var pulse=new ComicProgress(db,gid,runId,()->ctx.heartbeat(gid),30_000)) {
            var row=db.queryForMap("SELECT * FROM eh_comic_content WHERE gid=? AND run_id=?",gid,runId);
            String mode=(String)row.get("mode"), lang=(String)row.get("lang"), dir=(String)row.get("direction");
            boolean fast="FAST".equals(mode), deep="DEEP".equals(mode);
            error="提示词版本不存在，请重新分析";
            var prompt=promptOf(row);
            error="内网模型未就绪，请检查 /v1/info";
            var caps=ComicProgress.retry(pulse,evidence::capabilities);
            boolean vision=caps.path("vlm").path("available").asBoolean();
            boolean ocr=caps.path("ocr").path("available").asBoolean();
            boolean v4="4".equals(row.get("algorithm_version").toString());
            boolean v3=v4 || "3".equals(row.get("algorithm_version").toString());
            boolean useLayout=v3 || "2".equals(row.get("algorithm_version").toString());
            if(v3 && (!"narrative-3".equals(caps.path("qualityVersion").asText()) || !ComicProfiles.VERSION.equals(caps.path("profileVersion").asText()) || !caps.hasNonNull("auditVersion"))) {
                error="请升级 Image AI 至支持 V3 内容净化的版本或选择 V2";
                throw new IllegalStateException();
            }
            boolean worker=useLayout && caps.path("cpu").path("available").asBoolean()
                    && caps.path("cpu").path("stack").asInt()>=2;
            if(useLayout && !worker) {
                error="请先启动新版漫画版面识别服务";
                throw new IllegalStateException();
            }
            String orientation=(String)row.get("orientation");
            var stats=new ComicNarrative.Stats();
            stats.profile=v3;
            stats.v4=v4;
            stats.v49=v4 && ComicJoint.available(caps);
            stats.v48=stats.v49 || v4 && "v4.8".equals(caps.path("narrativeVersion").asText())
                    && "roles-3".equals(caps.path("roleCheckVersion").asText())
                    && "audit-2".equals(caps.path("auditVersion").asText());
            stats.v47=stats.v48 || v4 && "v4.7".equals(caps.path("narrativeVersion").asText())
                    && "roles-2".equals(caps.path("roleCheckVersion").asText());
            stats.v46=stats.v47 || v4 && "v4.6".equals(caps.path("narrativeVersion").asText())
                    && "claims-1".equals(caps.path("claimVersion").asText());
            stats.v45=stats.v46 || v4 && "v4.5".equals(caps.path("narrativeVersion").asText())
                    && "claims-1".equals(caps.path("claimVersion").asText());
            stats.v44=stats.v45 || v4 && "v4.4".equals(caps.path("narrativeVersion").asText())
                    && "claims-1".equals(caps.path("claimVersion").asText());
            stats.v43=stats.v44 || v4 && "v4.3".equals(caps.path("narrativeVersion").asText());
            if(!vision && !ocr && !worker) throw new IllegalStateException();
            var parts=new ArrayList<ComicEvidence.Part>();
            Set<String> sources=new TreeSet<>();
            error="归档读取或页面分析失败";
            archive.withBook(galleries.selectById(gid),pulse,(file,zip,pages)->{
                times.put("archive",System.currentTimeMillis()-start);
                var selected=sample(pages.size(),fast ? 24 : pages.size());
                stats.size=pages.size();
                stats.selected=selected.size();
                int budget=fast ? 6 : deep ? Math.max(16,pages.size()/3) : 12;
                var excluded=new HashSet<Integer>();
                var keys=keyframes(gid,pages,selected,budget,excluded,v4);
                db.update("UPDATE eh_comic_content SET total=?,models=? WHERE gid=? AND run_id=?",selected.size(),caps.toString(),gid,runId);
                int processed=0, extras=0;
                var purity=new ComicPurity();
                var prepared=new HashSet<Integer>();
                // Store OCR before selecting V3 evidence so earlier pages get the same watermark rules.
                if(v3) {
                    int done=0;
                    for(int n:selected) {
                        ComicProgress.phase(pulse,"PAGES",done,selected.size());
                        try {
                            byte[] img=ComicArchive.jpeg(zip,pages.get(n-1));
                            var cpu=page(gid,n,"cpu",img,lang,dir,caps,orientation+"/"+mode,null,null,times,failures,pulse);
                            var detail=details.prepare(gid,n,cpu,!cpu.has("blocks"),readingDirection(lang,dir));
                            if(cpu.has("blocks") && !cpu.has("qrBoxes")) {
                                // Existing OCR caches retain their evidence key and all manual corrections.
                                var qr=page(gid,n,"qr",img,lang,dir,caps,"qr-v1",null,null,times,failures,pulse);
                                if(qr.has("qrBoxes")) detail.set("qrBoxes",qr.get("qrBoxes"));
                            }
                            if(v4) details.restore(gid,n,detail,img);
                            purity.scan(detail);
                            details.save(gid,runId,n,detail,"");
                            prepared.add(n);
                        } catch(ActivityCompletionException cancel) { throw cancel; }
                        catch(java.io.IOException | IllegalArgumentException badPage) { failures.add(n); }
                        db.update("UPDATE eh_comic_content SET processed=?,stage_done=?,failures=? WHERE gid=? AND run_id=?",
                                ++done,done,json.writeValueAsString(failures),gid,runId);
                    }
                }
                var assessments=v4?roles.prepare(gid,runId,zip,pages,selected.stream().filter(prepared::contains).toList(),caps,pulse):null;
                for(int n:selected) {
                    ComicProgress.phase(pulse,v4?"EVIDENCE":v3?"CLEAN":"PAGES",processed,selected.size());
                    if(v3 && !prepared.contains(n)) { processed++; continue; }
                    try {
                        byte[] img=v3?null:ComicArchive.jpeg(zip,pages.get(n-1));
                        JsonNode text=json.createObjectNode(), layout=json.createObjectNode();
                        String reading=readingDirection(lang,dir);
                        if(worker && !v3) text=page(gid,n,"cpu",img,lang,dir,caps,orientation+"/"+mode,null,null,times,failures,pulse);
                        boolean degraded=useLayout && !text.has("blocks");
                        if(ocr && !useLayout) {
                            String fallback="vertical".equals(orientation) && Set.of("ja","zh").contains(lang) ? lang+"-vert":lang;
                            text=page(gid,n,"ocr",img,fallback,reading,caps,"",null,null,times,failures,pulse);
                        }
                        var detail=v3 ? (ObjectNode)details.detail(gid,runId,n)
                                : useLayout ? details.prepare(gid,n,text,degraded,reading) : null;
                        if(v3) purity.apply(detail,excluded.contains(n),v4);
                        if(v4) {
                            var role=assessments.get(n);
                            if(ComicPagePolicy.needsReview(detail,role)) {
                                var cap=caps.path("pageRole");
                                if(vision && cap.path("available").asBoolean() && "role-1".equals(cap.path("version").asText())) {
                                    // Review the unmasked image. An unavailable advisory model must not lose the page.
                                    try {
                                        var thumb=ComicArchive.jpeg(zip,pages.get(n-1),null,896);
                                        var answer=page(gid,n,"role",thumb,lang,reading,caps,
                                                ComicPagePolicy.context(detail,role),null,null,times,new HashSet<>(),pulse);
                                        if("role-1".equals(answer.path("policyVersion").asText())) {
                                            role.put("visual",answer.path("category").asText());
                                            role.put("narrative",answer.path("narrative").asText());
                                        }
                                    } catch(java.io.IOException | IllegalArgumentException unavailable) {
                                        log.warn("页面复核不可用 gid={} page={}",gid,n);
                                    }
                                }
                                if(!role.has("visual")) role.put("reviewUnavailable",true);
                            }
                            ComicPageRoles.decide(detail,role,excluded.contains(n));
                        }
                        if(useLayout) {
                            text=detail;
                            reading=detail.path("direction").asText(reading);
                            stats.observe(detail);
                        }
                        if(!useLayout && deep && vision && !text.path("blocks").isEmpty())
                            layout=page(gid,n,"layout",img,lang,dir,caps,"",prompt.version(),prompt.layout(),times,failures,pulse);
                        String words=useLayout ? ComicPages.dialogue(detail) : dialogue(text,layout);
                        if(!words.isBlank() && (!v3 || !detail.path("nonStory").asBoolean())) sources.add(useLayout ? detail.path("backend").asText("cpu").toUpperCase(Locale.ROOT) : "OCR");
                        String scene="";
                        var blocks=text.path("blocks");
                        double score=0;
                        for(var block:blocks) score+=block.path("confidence").asDouble();
                        boolean weak=words.length()<8 || score<0.6*blocks.size();
                        boolean nonStory=v3?detail.path("nonStory").asBoolean():useLayout && excluded.contains(n);
                        if(useLayout) {
                            detail.put("nonStory",nonStory);
                            weak=stats.weak;
                        }
                        if(vision && !nonStory && (keys.contains(n) || (v4 && (words.isBlank() || excluded.contains(n))) || (weak && extras++<budget/2))) {
                            if(v3) img=ComicArchive.jpeg(zip,pages.get(n-1),detail);
                            String task=prompt.vision();
                            if(v3) task=limit(task,7900)+"。只描述正文，忽略水印、宣传、招募、店铺和网页信息。";
                            boolean tracking=stats.v45 && "crop-1".equals(caps.path("trackingVersion").asText());
                            if(stats.v49 && tracking) task=limit(task,7650)+"。仅描述动作与位置，禁止推测战斗、动机或人物关系。";
                            if(stats.v47 && tracking) task=limit(task,7740)+"。外观特征版本 "+limit(caps.path("cropEncoder").asText("gray-1"),200);
                            var desc=page(gid,n,tracking?"tracks":stats.v43?"scene":"vision",img,lang,reading,caps,limit(words,3000),prompt.version(),task,times,failures,pulse);
                            if(tracking) {
                                stats.visual.put(n,desc);
                                for(String key:List.of("actors","mentions")) if(desc.has(key)) detail.set(key,desc.get(key));
                            }
                            if(desc.has("events") && (!desc.path("events").isEmpty() || !desc.path("scene").asText("").isBlank())) {
                                if(useLayout) {
                                    // Ignore request IDs, timings and MySQL JSON key order when caching the story.
                                    var stable=json.createObjectNode();
                                    for(String key:List.of("events","scene","characters","actions","uncertain"))
                                        if(desc.has(key)) stable.set(key,desc.get(key));
                                    if(v3) ComicPurity.cleanScene(stable);
                                    if(!stable.path("events").isEmpty() || !stable.path("scene").asText("").isBlank())
                                        scene=stable.toString();
                                } else scene=desc.toString();
                                sources.add("VLM");
                            }
                        }
                        if(useLayout) {
                            if(stats.v45 && !nonStory) stats.ocr.put(n,words);
                            details.save(gid,runId,n,detail,scene);
                            if(v4) roles.save(gid,runId,n,detail,words,scene);
                            else if(!nonStory && (!scene.isEmpty() || !words.isEmpty())) parts.add(new ComicEvidence.Part(List.of(n),
                                    (words.isEmpty()?"":"原文 "+limit(words,900))+(scene.isEmpty()?"":"\n画面 "+limit(scene,550))));
                        } else if(!scene.isEmpty() || !words.isEmpty()) parts.add(new ComicEvidence.Part(
                                List.of(n),limit(words,1350)+"\n"+limit(scene,950)));
                    } catch (ActivityCompletionException cancel) { throw cancel; }
                    catch (java.io.IOException | IllegalArgumentException badPage) { failures.add(n); }
                    processed++;
                    db.update("UPDATE eh_comic_content SET processed=?,stage_done=?,failures=? WHERE gid=? AND run_id=?",
                            v3?selected.size():processed,processed,json.writeValueAsString(failures),gid,runId);
                }
                return true;
            });
            error="正文证据不足，请人工确认";
            if(v4) parts.addAll(roles.parts(gid,runId));
            if(parts.isEmpty()) throw new IllegalArgumentException();
            error="本地摘要模型不可用，页面缓存已保留";
            if(!caps.path("llm").path("available").asBoolean()) throw new IllegalStateException();
            long merge=System.currentTimeMillis();
            JsonNode story;
            String quality=null;
            if(useLayout) {
                error=v4?"剧情生成未通过校验，请核对分段、引用及重复内容后重试":"本地剧情生成未完成，请核对分段和页面证据后重试";
                var result=narrative.generate(gid,runId,parts,prompt,caps,stats,failures,pulse);
                story=result.story();
                if(v3) {
                    error="结构化元数据生成失败，请检查分段证据";
                    profiles.create(gid,runId,story,result.quality(),caps,prompt.version(),mode,pulse);
                }
                quality=result.quality().toString();
            } else {
                ComicProgress.phase(pulse,"FINAL",0,1);
                story=evidence.summarize(parts,String.valueOf(prompt.version()),prompt.segment(),prompt.finalPrompt(),pulse);
            }
            pulse.run();
            times.put("summary",System.currentTimeMillis()-merge);
            db.update("""
                UPDATE eh_comic_content SET draft=?,quality=?,source=?,status='DRAFT',stage='DONE',
                stage_done=1,stage_total=1,stage_attempt=1,duration_ms=?,timing=?,last_error=?
                WHERE gid=? AND run_id=?
                """,story.toString(),quality,String.join("+",sources),System.currentTimeMillis()-start,
                json.writeValueAsString(times),failures.isEmpty()?null:"部分页面失败，建议重试或核对证据",gid,runId);
        } catch (ActivityCompletionException cancel) { throw cancel; }
        catch(Exception failure) {
            boolean review=failure instanceof IllegalArgumentException ||
                    (failure instanceof RestClientResponseException r && r.getStatusCode().value()==422);
            String reason=ComicProgress.reason(failure);
            if("未获得可核实的原页引用".equals(failure.getMessage())) error=failure.getMessage();
            log.warn("漫画分析 gid={} run={} cause={} step={}",gid,runId,reason,error);
            db.update("UPDATE eh_comic_content SET status=?,last_error=?,duration_ms=? WHERE gid=? AND run_id=?",
                    review?"REVIEW":"FAILED",error+"（"+reason+"）",System.currentTimeMillis()-start,gid,runId);
            if(!review) throw io.temporal.failure.ApplicationFailure.newNonRetryableFailure(
                    error+" ("+reason+")","ComicGenerationFailed");
        }
    }

    private static String readingDirection(String lang,String dir) {
        return "auto".equals(dir) ? ("en".equals(lang)?"ltr":"rtl") : dir;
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
        String version=caps.path("qr".equals(kind)?"cpu":Set.of("ocr","cpu").contains(kind)?kind:"vlm").path("version").asText();
        try { return evidence.page(gid,page,kind,image,lang,dir,version,context,promptVersion,taskPrompt,pulse); }
        catch (org.springframework.web.client.RestClientException | IllegalStateException failure) {
            log.warn("漫画页面取证失败 gid={} page={} kind={} cause={}",gid,page,kind,ComicProgress.reason(failure));
            failed.add(page);
            return json.createObjectNode();
        } finally { times.merge(kind,System.currentTimeMillis()-start,Long::sum); }
    }
}
