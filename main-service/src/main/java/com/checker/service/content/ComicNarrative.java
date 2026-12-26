package com.checker.service.content;

import com.checker.service.content.ComicEvidence.Part;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

import static com.checker.service.content.ComicAnalysis.limit;

/** Each run uses independent, bounded chapters. Only original pages may enter the second-pass audit. */
@Service
@RequiredArgsConstructor
public class ComicNarrative {
    private final ComicEvidence evidence;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    static final class Stats {
        int size,selected,degraded,blocks,uncertain,ignored,truncated,manual,events,chapters,missingChapters;
        boolean weak,profile,v4,v43,v44,v45,v46,v47,v48,v49;
        String assessmentMode="production";
        int cacheHits,submitted,localChecks;
        List<ComicBenchmarks.Reference> baseline=List.of();
        String candidate,candidateVersion;
        List<String> reviewers=List.of();
        List<ComicBenchmarks.Reference> references=List.of();
        final Set<String> supportedTerms=new LinkedHashSet<>();
        final List<JsonNode> attempts=new ArrayList<>(),audits=new ArrayList<>();
        long generationMs;
        boolean benchmark() { return candidate!=null; }
        final Map<Integer,JsonNode> visual=new TreeMap<>();
        final Map<Integer,String> ocr=new TreeMap<>();
        int echoes;
        final Map<String,Integer> layers=new TreeMap<>(), repaired=new TreeMap<>(), issues=new TreeMap<>();
        int classified,templates,fallbacks;
        final List<Integer> differences=new ArrayList<>(), review=new ArrayList<>();
        int filteredBlocks,qrBoxes,filteredItems,rewrites;
        final List<Integer> excluded=new ArrayList<>();
        final List<Integer> filteredPages=new ArrayList<>();
        void generated(JsonNode result) {
            var report=result.path("qualityReport");
            for(var count:report.path("echoes")) echoes+=count.asInt();
            for(var field:report.path("repaired")) repaired.merge(field.asText(),1,Integer::sum);
            report.path("issues").fields().forEachRemaining(e->issues.merge(e.getKey()+"/"+e.getValue().asText(),1,Integer::sum));
            filteredItems+=result.path("filteredItems").asInt();
            rewrites+=result.path("qualityRetries").asInt();
        }
        void observe(JsonNode page) {
            if(profile) {
                int n=page.path("pageNumber").asInt();
                if(v4) {
                    page.path("ocrLayers").fields().forEachRemaining(e->layers.merge(e.getKey(),e.getValue().asInt(),Integer::sum));
                    var role=page.path("v4");
                    if(role.has("cosmo")) classified++;
                    if(role.path("template").asBoolean()) templates++;
                    if(role.path("disagrees").asBoolean()) differences.add(n);
                    if(role.path("review").asBoolean()) review.add(n);
                }
                if(page.path("nonStory").asBoolean()) excluded.add(n);
                int codes=page.path("manualInclude").asBoolean()?0:page.path("qrBoxes").size();
                qrBoxes+=codes;
                filteredBlocks+=page.path("filteredBlocks").asInt();
                if(codes>0 || page.path("filteredBlocks").asInt()>0) filteredPages.add(n);
            }
            if(page.path("degraded").asBoolean()) degraded++;
            if(page.path("truncated").asBoolean()) truncated++;
            int accepted=0, good=0;
            for(var line:page.path("blocks")) {
                blocks++;
                if(line.path("manual").asBoolean()) manual++;
                if(!line.path("accepted").asBoolean()) { ignored++; continue; }
                accepted++;
                if(line.path("review").asBoolean()) uncertain++;
                else good++;
            }
            weak=good==0 || good*2<accepted || accepted*2<page.path("blocks").size();
        }
    }

    record Result(JsonNode story,JsonNode quality) {}

    private JsonNode stage(long gid,List<Part> parts,boolean last,boolean timeline,String model,Stats stats,
                           ComicPromptService.PromptSet prompt,Runnable pulse) throws Exception {
        pulse.run();
        boolean profile=stats.profile;
        String instruction=last ? prompt.finalPrompt() : prompt.segment();
        if(profile && last && instruction.equals(ComicPromptService.DEFAULT_FINAL))
            instruction="生成约200至300字的中文无剧透简介，保留人物动机、处境和故事看点。";
        String extra=last ? "各分段是证据窗口，不一定是不同故事。依据有页码的事件归纳主线，不补写因果。"
                : "仅概括当前分段的情节，区分独立故事。";
        if(stats.v4) {
            if(last && prompt.finalPrompt().equals(ComicPromptService.DEFAULT_FINAL))
                instruction="生成有事实依据的中文无剧透简介，保留人物处境和行动动机，信息不足时简写。";
            extra+="优先采用对白与旁白，框外参考和存疑文字不得单独作为事实。仅写每段新增事件，不重复描述同一画面。";
        }
        if(instruction.length()+extra.length()<=8000) instruction+=extra;
        String material=json.writeValueAsString(List.of(stats.v49?"narrative-v4.9":stats.v48?"narrative-v4.8":stats.v47?"narrative-v4.7":stats.v46?"narrative-v4.6":stats.v45?"narrative-v4.5":stats.v44?"narrative-v4.4":stats.v43?"narrative-v4.3":stats.v4?"narrative-v4.3-legacy":profile?ComicProfiles.VERSION+"-narrative-3":"narrative-v2.2",last,timeline,model,
                prompt.version(),instruction,parts));
        String key=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(material.getBytes(StandardCharsets.UTF_8)));
        List<String> cached=stats.benchmark()?List.of():db.queryForList("SELECT result FROM eh_comic_stage_cache WHERE gid=? AND cache_key=?",
                String.class,gid,key);
        if(!cached.isEmpty()) return json.readTree(cached.get(0));
        var result=stats.v48
                ? evidence.request(parts,last,String.valueOf(prompt.version()),instruction,pulse,timeline,true,stats.v49?"v4.9":"v4.8",stats.candidate)
                : stats.v47
                ? evidence.semanticStory(parts,last,String.valueOf(prompt.version()),instruction,pulse,timeline)
                : stats.v46
                ? evidence.split(parts,last,String.valueOf(prompt.version()),instruction,pulse,timeline)
                : stats.v45
                ? evidence.tracked(parts,last,String.valueOf(prompt.version()),instruction,pulse,timeline)
                : stats.v44
                ? evidence.timeline(parts,last,String.valueOf(prompt.version()),instruction,pulse,timeline)
                : stats.v43
                ? evidence.narrative(parts,last,String.valueOf(prompt.version()),instruction,pulse,timeline)
                : profile
                ? evidence.profile(parts,last,String.valueOf(prompt.version()),instruction,pulse,timeline)
                : evidence.call(parts,last,String.valueOf(prompt.version()),instruction,pulse,timeline);
        if(stats.v48 && result instanceof ObjectNode row) {
            if(stats.benchmark() && !stats.candidate.equals(row.path("modelVersion").asText().split(":",2)[0]))
                throw new IllegalStateException("评测候选发生变化");
            if(stats.benchmark()) {
                if(stats.candidateVersion==null) stats.candidateVersion=row.path("modelVersion").asText();
                if(!stats.candidateVersion.equals(row.path("modelVersion").asText()))
                    throw new IllegalStateException("评测权重版本变化");
            }
            stats.generationMs+=row.path("inference_ms").asLong();
            if(row.has("rawAttempts")) {
                var raw=row.remove("rawAttempts");
                if(stats.benchmark()) raw.forEach(stats.attempts::add);
                if(last) row.set("rawAttempts",raw);
            }
        }
        if(profile) ComicPurity.cleanOutput(result);
        if(!stats.benchmark() && (profile || result.hasNonNull("modelVersion")) && !model.equals(result.path("modelVersion").asText()))
            throw new IllegalStateException("摘要模型版本已变化");
        if(!stats.benchmark()) db.update("""
                INSERT INTO eh_comic_stage_cache(gid,cache_key,result) VALUES(?,?,?)
                ON DUPLICATE KEY UPDATE result=VALUES(result)
                """,gid,key,result.toString());
        return result;
    }

    static Part reduce(JsonNode chapter) {
        Set<Integer> pages=new TreeSet<>();
        chapter.path("evidencePages").forEach(p->pages.add(p.asInt()));
        var text=new StringBuilder();
        for(var start:chapter.path("storyStarts")) {
            int n=start.path("page").asInt();
            pages.add(n);
            text.append("第").append(n).append("页分篇线索「").append(start.path("cue").asText()).append("」 ");
        }
        text.append(chapter.path("summary").asText()).append(" ");
        for(var event:chapter.path("events")) {
            int n=event.path("page").asInt();
            pages.add(n);
            text.append("第").append(n).append("页 ").append(event.path("action").asText()).append(" ");
        }
        for(var link:chapter.path("links")) {
            int n=link.path("page").asInt();
            pages.add(n);
            text.append("第").append(n).append("页 ").append(link.path("source").asText())
                    .append("与").append(link.path("target").asText()).append(" ")
                    .append(link.path("relation").asText()).append(" ");
        }
        for(String field:List.of("characters","relationships","uncertain"))
            if(!chapter.path(field).isEmpty()) text.append(field).append(" ").append(chapter.path(field)).append(" ");
        text.append(chapter.path("plot").asText(""));
        return new Part(List.copyOf(pages),limit(text.toString(),chapter.has("profileVersion") ? 1250 : 950));
    }

    // Never promote a rejected model response to a successful cache entry.
    private JsonNode excerpt(String run,List<Part> batch,boolean timeline,Exception cause) {
        var chapter=json.createObjectNode().put("profileVersion",ComicProfiles.VERSION)
                .put("fallback",true).put("fallbackReason",ComicProgress.reason(cause));
        var cited=chapter.putArray("evidencePages");
        var events=chapter.putArray("events");
        chapter.putArray("facets");
        chapter.putArray("links");
        var snippets=new StringJoiner(" ");
        for(var part:batch) {
            part.pages().forEach(cited::add);
            int n=part.pages().get(0);
            String snippet=part.text().strip();
            if(timeline) {
                var rows=db.queryForList("SELECT dialogue,scene FROM eh_comic_v4_evidence WHERE run_id=? AND page_no=? AND included=1",run,n);
                if(!rows.isEmpty()) {
                    var row=rows.get(0);
                    String dialogue=Objects.toString(row.get("dialogue"),"");
                    try {
                        var scene=json.readTree(Objects.toString(row.get("scene"),"{}"));
                        var lines=new LinkedHashSet<String>();
                        String place=scene.path("scene").asText("").strip();
                        if(!place.isEmpty()) lines.add(place);
                        for(var event:scene.path("events")) {
                            if(!event.isTextual() || event.asText().isBlank()) continue;
                            String action=limit(event.asText(),100);
                            events.addObject().put("page",n).put("action",action);
                            lines.add(action);
                            break;
                        }
                        for(String line:dialogue.split("\\R")) {
                            if(line.startsWith("存疑：") || line.startsWith("框外参考：") || line.isBlank()) continue;
                            lines.add(line);
                        }
                        if(lines.isEmpty()) lines.add(dialogue);
                        snippet=String.join(" ",lines);
                    } catch(java.io.IOException invalid) { snippet=dialogue; }
                }
            }
            snippets.add("第"+n+"页 "+limit(snippet.strip(),140));
        }
        return chapter.put("summary",snippets.toString());
    }

    Result generate(long gid,String run,List<Part> pages,ComicPromptService.PromptSet prompt,JsonNode caps,
                    Stats stats,Set<Integer> failures,Runnable pulse) throws Exception {
        String model=caps.path("llm").path("version").asText();
        boolean timeline=caps.hasNonNull("auditVersion");
        List<Part> layer=new ArrayList<>();
        var completed=new ArrayList<Integer>();
        var originals=new ArrayList<JsonNode>();
        var continuity=new ComicContinuity();
        String verifier=caps.path("verify").path("version").asText(model);
        var ledger=stats.v44?new ComicLedger(json,evidence,pages,verifier,pulse):null;
        if(stats.v49) {
            stats.baseline=ComicScore49.baseline(pages);
            ledger.enableJoint(stats);
        } else if(stats.v48) ledger.enableLayers();
        else if(stats.v47) ledger.enableRoles();
        if(stats.v45) ledger.enableTracking(stats.ocr,stats.visual);
        // Fixed boundaries keep later chapters cacheable after a local edit or blank page.
        Map<Integer,List<Part>> windows=new TreeMap<>();
        var selected=ComicAnalysis.sample(stats.size,stats.selected);
        for(var page:pages) {
            int number=page.pages().get(0);
            int position=stats.benchmark()?0:stats.selected<stats.size ? Collections.binarySearch(selected,number) : number-1;
            windows.computeIfAbsent(Math.max(0,position)/5,i->new ArrayList<>()).add(page);
        }
        // Finish the generation pass before verification so a shared GPU loads each model once per pass.
        var generated=new LinkedHashMap<Integer,JsonNode>();
        for(var window:windows.entrySet()) {
            var batch=window.getValue();
            JsonNode chapter;
            ComicProgress.phase(pulse,"CHAPTERS",stats.chapters,windows.size());
            stats.chapters++;
            try { chapter=stage(gid,batch,false,timeline,model,stats,prompt,pulse); }
            catch(RestClientException | IllegalArgumentException bad) {
                if(stats.benchmark()) throw bad;
                if(!stats.v4) {
                    if(!(bad instanceof org.springframework.web.client.RestClientResponseException http)
                            || (http.getStatusCode().value()!=422 && (stats.profile || http.getStatusCode().value()!=502))) throw bad;
                    stats.missingChapters++;
                    continue;
                }
                chapter=excerpt(run,batch,true,bad);
                stats.fallbacks++;
            }
            generated.put(window.getKey(),chapter);
        }
        if(stats.v49) ledger.registerBoundaries(generated.values());
        for(var window:generated.entrySet()) {
            var batch=windows.get(window.getKey());
            var chapter=window.getValue();
            if(stats.v46) ComicProgress.phase(pulse,"VERIFY",completed.size(),generated.size());
            var input=ledger==null?reduce(chapter):ledger.chapter((ObjectNode)chapter,batch);
            if(stats.v48) for(var facet:chapter.path("facets")) {
                String value=ComicFeatures.clean(facet.path("value").asText(""));
                int page=facet.path("page").asInt();
                if(!Set.of("character","setting","relationship").contains(facet.path("kind").asText())
                        && value.length()>=2 && !ComicPurity.placeholder(value) && !ComicPurity.supplemental(value)
                        && stats.ocr.getOrDefault(page,"").lines().anyMatch(line->!line.startsWith("存疑：")
                        && !line.startsWith("框外参考：") && !ComicPurity.supplemental(line) && line.contains(value)))
                    stats.supportedTerms.add(value);
            }
            if(stats.v4) originals.add(chapter);
            stats.generated(chapter);
            stats.events+=chapter.path("events").size();
            if(!stats.benchmark()) db.update("INSERT INTO eh_comic_chapter(run_id,chapter_no,pages,story) VALUES(?,?,?,?) "+
                    "ON DUPLICATE KEY UPDATE pages=VALUES(pages),story=VALUES(story)",
                    run,window.getKey()+1,json.writeValueAsString(batch.stream().flatMap(p->p.pages().stream()).toList()),
                    chapter.toString());
            completed.add(window.getKey()+1);
            if(stats.profile) continuity.collect(chapter);
            layer.add(input);
        }
        if(layer.isEmpty()) throw new IllegalArgumentException("缺少可信事件");
        // A redelivered activity can have earlier rows. Only verified windows enter this run's profile.
        var args=new ArrayList<Object>();
        args.add(run);
        args.addAll(completed);
        if(!stats.benchmark()) db.update("DELETE FROM eh_comic_chapter WHERE run_id=? AND chapter_no NOT IN ("+
                String.join(",",Collections.nCopies(completed.size(),"?"))+")",args.toArray());
        while(layer.size()>6) {
            List<Part> next=new ArrayList<>();
            for(int i=0;i<layer.size();i+=6) {
                ComicProgress.phase(pulse,"MERGE",i/6,(layer.size()+5)/6);
                var batch=layer.subList(i,Math.min(layer.size(),i+6));
                JsonNode merged;
                try { merged=stage(gid,batch,false,false,model,stats,prompt,pulse); }
                catch(RestClientException | IllegalArgumentException bad) {
                    if(!stats.v4) throw bad;
                    merged=excerpt(run,batch,false,bad);
                    stats.fallbacks++;
                }
                stats.generated(merged);
                next.add(reduce(merged));
            }
            layer=next;
        }
        ComicProgress.phase(pulse,"FINAL",0,1);
        JsonNode story;
        try {
            story=stage(gid,continuity.withIndex(layer),true,false,model,stats,prompt,pulse);
        } catch(RestClientException | IllegalArgumentException failure) {
            // Do not disguise transport, authentication or configuration failures as successful generation.
            if(stats.benchmark() || !stats.v4 || !(failure instanceof IllegalArgumentException ||
                    failure instanceof org.springframework.web.client.RestClientResponseException http
                            && http.getStatusCode().value()==422)) throw failure;
            story=reviewDraft(originals,model,ComicProgress.reason(failure));
            if(story==null) throw failure;
        }
        if(stats.benchmark()) model=stats.candidateVersion;
        ObjectNode original=stats.v48?story.deepCopy():null;
        if(ledger!=null) ledger.finish((ObjectNode)story);
        if(stats.v48) ComicAssessment.clean((ObjectNode)story,original,pages,stats);
        if(stats.v46) ((ObjectNode)story).put("narrativeVersion",stats.v49?"v4.9":stats.v48?"v4.8":stats.v47?"v4.7":"v4.6").put("verificationModel",verifier);
        var sample=stats.profile ? auditPages(pages,story,continuity.reviewPages()) : auditPages(pages,story);
        JsonNode audit=null;
        if(stats.v48 && !sample.isEmpty()) {
            ComicProgress.phase(pulse,"AUDIT",0,1);
            audit=ComicAssessment.review(evidence,story,sample,verifier,stats,pulse);
        } else if(timeline && !sample.isEmpty()) {
            ComicProgress.phase(pulse,"AUDIT",0,1);
            try {
                var draft=(ObjectNode)story.deepCopy();
                draft.remove(List.of("timeline","identities","factChecks","visualTracks","entityMentions","changes","repairs"));
                var result=evidence.evaluate(draft,sample,pulse);
                if(validAudit(result,sample,verifier)) audit=result;
            } catch(RestClientException unavailable) {
                // Keep the editable draft. Missing verification must never be a passing grade.
            }
        }
        var quality=grade(story,audit,sample,stats,pages.size(),failures.size());
        if(stats.profile) {
            quality.put("version",ComicProfiles.VERSION);
            stats.generated(story);
            var purity=quality.putObject("purity");
            purity.put("filteredBlocks",stats.filteredBlocks).put("qrBoxes",stats.qrBoxes)
                    .put("filteredItems",stats.filteredItems).put("qualityRetries",stats.rewrites);
            purity.set("excludedPages",json.valueToTree(stats.excluded));
            purity.set("filteredPages",json.valueToTree(stats.filteredPages));
            if(ledger!=null) ledger.report(quality);
            quality.put("qualityVersion",stats.v49?"v4.9":stats.v48?"v4.8":stats.v47?"v4.7":stats.v46?"v4.6":stats.v45?"v4.5":stats.v44?"v4.4":stats.v43?"v4.3":caps.path("qualityVersion").asText("legacy"));
            if(stats.v4) {
                quality.set("ocrLayers",json.valueToTree(stats.layers));
                purity.put("echoes",stats.echoes);
                purity.set("repaired",json.valueToTree(stats.repaired));
                purity.set("issues",json.valueToTree(stats.issues));
                quality.set("failedPages",json.valueToTree(failures));
            }
            continuity.review(quality,story);
            if(stats.v45) {
                quality.put("evidenceAnchors",ledger.anchors((ObjectNode)story));
                if(!stats.v49) ComicRevision.assess((ObjectNode)story,quality,pages.size());
                if(stats.v49) ComicScore49.assess((ObjectNode)story,original,quality,stats,pages,model);
                else if(stats.v48) ComicAssessment.assess((ObjectNode)story,original,quality,stats,pages,model);
                else if(stats.v47) ComicQuality.review((ObjectNode)story,quality,model,verifier);
            }
        }
        return new Result(story,quality);
    }

    /** Only validated chapter summaries or page-backed actions can form a manual-review draft.
     * Never copy the rejected output or raw OCR, or store this substitute in the generation cache. */
    ObjectNode reviewDraft(List<JsonNode> chapters,String model,String cause) {
        record Passage(String text,List<Integer> pages) {}
        var options=new ArrayList<Passage>();
        var seen=new HashSet<String>();
        for(var chapter:chapters) {
            var refs=new TreeSet<Integer>();
            chapter.path("evidencePages").forEach(n->refs.add(n.asInt()));
            if(refs.isEmpty()) continue;
            if(chapter.path("fallback").asBoolean()) {
                for(var event:chapter.path("events")) {
                    int n=event.path("page").asInt();
                    String text=event.path("action").asText("").strip();
                    if(!refs.contains(n) || text.length()<4 || ComicPurity.promotional(text) || !seen.add(text)) continue;
                    options.add(new Passage(text,List.of(n)));
                }
            } else {
                String text=chapter.path("summary").asText("").strip();
                if(text.length()>=4 && !ComicPurity.promotional(text) && seen.add(text))
                    options.add(new Passage(text,List.copyOf(refs)));
            }
        }
        if(options.isEmpty()) return null;
        var selected=new TreeSet<Integer>();
        var detail=new StringJoiner("\n");
        String first=null;
        for(int i:ComicAnalysis.sample(options.size(),12)) {
            var item=options.get(i-1);
            if(selected.size()+item.pages.size()>12 || detail.length()+item.text.length()+1>1800) continue;
            if(first==null) first=item.text;
            detail.add(item.text);
            selected.addAll(item.pages);
        }
        if(first==null) return null;
        var draft=json.createObjectNode().put("summary",first).put("detailedSummary",detail.toString())
                .put("storyForm","uncertain").put("background","").put("mainConflict","").put("endingType","")
                .put("profileVersion",ComicProfiles.VERSION).put("modelVersion",model)
                .put("fallback",true).put("fallbackReason",cause);
        draft.set("evidencePages",json.valueToTree(selected));
        return draft;
    }

    static List<Part> auditPages(List<Part> pages,JsonNode story) {
        return auditPages(pages,story,null);
    }

    static List<Part> auditPages(List<Part> pages,JsonNode story,Set<Integer> priority) {
        Set<Integer> chosen=new LinkedHashSet<>();
        story.path("evidencePages").forEach(p->chosen.add(p.asInt()));
        if(chosen.isEmpty() || chosen.size()>12) return List.of();
        Set<Integer> available=new HashSet<>();
        pages.forEach(p->available.add(p.pages().get(0)));
        if(!available.containsAll(chosen)) return List.of();
        // V3 keeps all citations plus an independent, uniformly spaced sample and relationship checks.
        if(priority!=null) {
            for(int i:ComicAnalysis.sample(pages.size(),8)) chosen.add(pages.get(i-1).pages().get(0));
            for(int n:priority) {
                if(chosen.size()>=24) break;
                if(available.contains(n)) chosen.add(n);
            }
        }
        for(int i:ComicAnalysis.sample(pages.size(),12)) {
            if(chosen.size()>=12) break;
            chosen.add(pages.get(i-1).pages().get(0));
        }
        int budget=Math.min(1300,(priority==null?6000:5400)/chosen.size());
        return pages.stream().filter(p->chosen.contains(p.pages().get(0))).map(p->{
            String text=p.text();
            int split=text.indexOf("\n画面 ");
            if(split>0 && text.length()>budget) text=limit(text.substring(0,split),budget/2)
                    +limit(text.substring(split),budget/2);
            return new Part(p.pages(),limit(text,budget));
        }).toList();
    }

    static boolean validAudit(JsonNode audit,List<Part> sample,String model) {
        if(audit==null || !model.equals(audit.path("modelVersion").asText()) || audit.path("reason").asText("").isBlank()
                || !audit.path("evidencePages").isArray() || audit.path("evidencePages").isEmpty()
                || !Set.of("supported","contradicted","uncertain").contains(audit.path("facts").asText())
                || !Set.of("supported","contradicted","uncertain","absent").contains(audit.path("cast").asText())) return false;
        for(String field:List.of("omissions","mixedStories","sceneOnly","noisy"))
            if(!audit.path(field).isBoolean()) return false;
        for(var n:audit.path("evidencePages"))
            if(!n.isIntegralNumber() || sample.stream().noneMatch(p->p.pages().contains(n.asInt()))) return false;
        return true;
    }

    ObjectNode grade(JsonNode story,JsonNode audit,List<Part> sample,Stats s,int covered,int failures) {
        var q=json.createObjectNode();
        var warnings=q.putArray("warnings");
        int score=100;
        if(s.v4) {
            var report=q.putObject("pageStream").put("mode","shadow").put("classified",s.classified)
                    .put("templates",s.templates).put("fallbacks",s.fallbacks);
            report.set("differences",json.valueToTree(s.differences));
            report.set("review",json.valueToTree(s.review));
            if(story.path("fallback").asBoolean()) {
                q.put("finalFallback",true).put("fallbackReason",story.path("fallbackReason").asText());
                warnings.add("整本生成未通过校验，当前草稿仅由分段证据整理，可能包含剧透。请逐段核对或重试。");
                score-=25;
            }
            if(!s.benchmark() && s.classified<s.selected) warnings.add("部分页面缺少 CoSMo 分类，已沿用本地判断");
            if(!s.review.isEmpty()) warnings.add("存在跨作品重复页或分类分歧，请核对页面用途");
            if(s.fallbacks>0) { warnings.add("部分分段生成失败，已保留原页摘录，请复核"); score-=10; }
        }
        if(audit==null) { warnings.add("语义复核不可用或引用无效，未验证草稿"); }
        else {
            q.set("audit",audit);
            String facts=audit.path("facts").asText(),cast=audit.path("cast").asText();
            if(!facts.equals("supported")) {
                boolean conflict=facts.equals("contradicted");
                warnings.add(conflict?"剧情与原页冲突":"关键情节缺少直接证据");
                score-=conflict?45:25;
            }
            if(!cast.equals("supported") && !(cast.equals("absent") && story.path("relationships").isEmpty()
                    && story.path("characters").isEmpty())) {
                warnings.add("人物身份或关系待核实"); score-=20;
            }
            if(audit.path("mixedStories").asBoolean()) { warnings.add("可能合并了独立故事"); score-=25; }
            if(audit.path("omissions").asBoolean()) { warnings.add("可能遗漏关键事件"); score-=15; }
            if(audit.path("sceneOnly").asBoolean()) { warnings.add("偏重画面描述，缺少情节"); score-=20; }
            if(audit.path("noisy").asBoolean()) { warnings.add("文本噪声可能影响剧情"); score-=10; }
        }
        if(s.events==0) { warnings.add("未提取到可定位的事件"); score-=10; }
        if(s.degraded>0) { warnings.add("部分页面改用备用识别或缺少版面证据，请复核"); score-=10; }
        if(s.truncated>0 || failures>0 || s.missingChapters>0) { warnings.add("存在截断、失败或跳过的分段"); score-=10; }
        if(covered*2<s.selected || covered<Math.min(s.size,2)) { warnings.add("正文证据覆盖不足"); score-=15; }
        if((s.uncertain+s.ignored)*3>s.blocks) { warnings.add("超过三分之一文字区域存疑或被过滤"); score-=10; }
        if(!story.path("uncertain").isEmpty()) { warnings.add("摘要模型标注了不确定信息"); score-=5; }
        if(s.selected<s.size) warnings.add("仅分析了抽样页，需核对未采样情节");
        if(audit!=null && audit.path("evidencePages").size()==1 && covered>=5) {
            warnings.add("复核结论只引用了一页，需检查跨页情节");
            score-=10;
        }
        if(audit==null) q.putNull("score"); else q.put("score",Math.max(0,score));
        q.set("checkedPages",json.valueToTree(audit==null?List.of():sample.stream().map(p->p.pages().get(0)).toList()));
        return q.put("requiresReview",!warnings.isEmpty()).put("version","v2.1").put("totalPages",s.size)
                .put("selected",s.selected).put("covered",covered).put("degraded",s.degraded)
                .put("blocks",s.blocks).put("uncertain",s.uncertain).put("ignored",s.ignored)
                .put("manual",s.manual).put("events",s.events).put("chapters",s.chapters)
                .put("missingChapters",s.missingChapters);
    }
}
