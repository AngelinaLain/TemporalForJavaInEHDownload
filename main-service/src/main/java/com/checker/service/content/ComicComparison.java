package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ComicComparison {
    public record Request(long gid,int page,String model,String fingerprint,String judge) {}
    private final JdbcTemplate db;
    private final ComicEvidence ai;
    private final ObjectMapper json;

    record Sample(String fingerprint,List<ComicEvidence.Part> parts,Map<Integer,JsonNode> observations) {
        Sample(String fingerprint,List<ComicEvidence.Part> parts) { this(fingerprint,parts,Map.of()); }
    }

    public ObjectNode run(Request request) {
        return execute(request,prepare(request));
    }

    Sample prepare(Request request) {
        if(request.gid<=0 || request.page<1 || request.model==null ||
                !request.model.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,94}--(cpu|gpu)"))
            throw new IllegalArgumentException("请输入有效画廊、起始页和模型");
        var observations=new TreeMap<Integer,JsonNode>();
        var sample=db.query("""
                SELECT e.page_no,e.dialogue,e.scene,l.detail->'$.actors',l.detail->'$.mentions'
                FROM eh_comic_v4_evidence e
                LEFT JOIN eh_comic_page_layout l ON l.run_id=e.run_id AND l.gid=e.gid AND l.page_no=e.page_no
                JOIN eh_comic_content c ON c.run_id=e.run_id AND c.gid=e.gid
                WHERE c.gid=? AND e.included=1 AND e.page_no>=? AND e.page_no<?
                ORDER BY e.page_no LIMIT 5
                """,(rs,i)->{
                    int page=rs.getInt(1);
                    String text=segment(rs.getString(2),rs.getString(3));
                    if(!text.isBlank()) try {
                        var data=json.createObjectNode();
                        if(rs.getString(4)!=null) data.set("actors",json.readTree(rs.getString(4)));
                        if(rs.getString(5)!=null) data.set("mentions",json.readTree(rs.getString(5)));
                        if(rs.getString(3)!=null) data.set("scene",json.readTree(rs.getString(3)));
                        if(!data.isEmpty()) observations.put(page,data);
                    } catch(java.io.IOException ignored) { /* Older rows can still supply text. */ }
                    return new ComicEvidence.Part(List.of(page),text);
                },request.gid,request.page,(long)request.page+5)
                .stream().filter(p->!p.text().isBlank()).toList();
        if(sample.isEmpty()) throw new IllegalArgumentException("这五页没有可用的 V4 正文证据，请更换页段或画廊");
        String fingerprint;
        try {
            fingerprint=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(List.of(sample,observations)).getBytes(StandardCharsets.UTF_8)));
        } catch(java.io.IOException | NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        if(request.fingerprint!=null && !fingerprint.equals(request.fingerprint))
            throw new IllegalArgumentException("证据已变化，请重新开始整组评测");
        return new Sample(fingerprint,sample,observations);
    }

    ObjectNode execute(Request request,Sample frozen) {
        var sample=frozen.parts();
        var fingerprint=frozen.fingerprint();
        var response=ai.compare(request.model,sample);
        if(!(response instanceof ObjectNode result) || !request.model.equals(result.path("model").asText())
                || !result.path("judge").isTextual()
                || request.judge!=null && !request.judge.equals(result.path("judge").asText()))
            throw new IllegalArgumentException("核验模型或评测配置发生变化，请重新对照");
        result.put("fingerprint",fingerprint);
        if(result.path("story") instanceof ObjectNode story) metrics(result,story,sample);
        return result;
    }

    ObjectNode pipeline(Request request,ComicBenchmarks.Frozen frozen,JsonNode caps,Runnable pulse) {
        if(!request.judge.equals(caps.at("/verify/version").asText()) ||
                !ComicJoint.available(caps) && (!"v4.8".equals(caps.path("narrativeVersion").asText()) ||
                !"audit-2".equals(caps.path("auditVersion").asText()) ||
                !"roles-3".equals(caps.path("roleCheckVersion").asText())))
            throw new IllegalArgumentException("核验配置已更改");
        var stats=new ComicNarrative.Stats();
        stats.v4=stats.profile=stats.v43=stats.v44=stats.v45=stats.v46=stats.v47=stats.v48=true;
        stats.v49=ComicJoint.available(caps);
        stats.assessmentMode=frozen.mode()==null?"full":frozen.mode();
        stats.candidate=request.model;
        stats.reviewers=frozen.reviewers();
        stats.references=frozen.references();
        if(frozen.evidence().observations()!=null) stats.visual.putAll(frozen.evidence().observations());
        var pages=new ArrayList<ComicEvidence.Part>();
        for(var part:frozen.evidence().parts()) {
            String[] sides=part.text().split("(?m)^画面：",2);
            var words=sides[0].strip();
            int n=part.pages().get(0);
            stats.ocr.put(n,words);
            stats.blocks+=(int)words.lines().count();
            String text="原文 "+words;
            var detail=stats.visual.get(n);
            if(detail!=null && detail.path("scene").isObject()) {
                var raw=detail.path("scene");
                var visual=json.createObjectNode();
                String desc=raw.path("scene").asText("");
                if(!ComicPurity.supplemental(desc)) visual.put("scene",ComicAnalysis.limit(desc,420));
                var actions=visual.putArray("events");
                for(var event:raw.path("events")) if(actions.size()<6 && !ComicPurity.supplemental(event.asText()))
                    actions.add(ComicAnalysis.limit(event.asText(),165));
                text+="\n画面 "+visual;
            } else if(sides.length>1) {
                var visual=json.createObjectNode().put("scene",sides[1].strip());
                text+="\n画面 "+visual;
            }
            pages.add(new ComicEvidence.Part(part.pages(),text));
        }
        stats.size=stats.selected=pages.size();
        var prompt=new ComicPromptService.PromptSet(1,"","","概括本段事件，区分已发生与推测。",
                "概括样本页的剧情和具体转折，不推断段外事件，不填写整本结局。","固定证据 V4.8",true,"");
        long start=System.currentTimeMillis();
        ComicNarrative.Result evaluation;
        try {
            evaluation=new ComicNarrative(ai,db,json).generate(request.gid,"benchmark",pages,prompt,caps,stats,Set.of(),pulse);
        } catch(RuntimeException ex) { throw ex; }
        catch(Exception ex) { throw new IllegalStateException("评测失败",ex); }
        ObjectNode story=evaluation.story().deepCopy();
        story.remove("rawAttempts");
        var q=evaluation.quality();
        var result=json.createObjectNode().put("model",request.model).put("modelVersion",stats.candidateVersion)
                .put("version",stats.v49?"v4.9":"v4.8").put("assessmentMode",stats.assessmentMode).put("judge",request.judge).put("fingerprint",frozen.evidence().fingerprint())
                .put("status","ok").put("generationMs",stats.generationMs).put("totalMs",System.currentTimeMillis()-start)
                .put("possibleRefusal",story.path("possibleRefusal").asBoolean()).put("auditMissing",!q.hasNonNull("audit"));
        result.set("story",story);
        result.set("warnings",q.path("warnings"));
        result.set("pages",json.valueToTree(pages.stream().map(p->p.pages().get(0)).toList()));
        result.set("rawAttempts",json.valueToTree(stats.attempts));
        result.set("quality",q);
        if(q.hasNonNull("audit")) result.set("audit",q.get("audit"));
        result.set("metrics",q.get("independent"));
        var issues=result.putArray("issues");
        for(var item:q.at("/audit/issues")) issues.add(item);
        if(q.at("/independent/disagreement").asBoolean()) issues.add("disagreement");
        if(q.at("/independent/invalidReviews").asInt()>0) issues.add("quarantined");
        return result;
    }

    String segment(String words,String scene) {
        var clean=new StringJoiner("\n");
        for(String line:words.split("\\R")) if(!line.startsWith("框外参考：") && !line.startsWith("存疑：")
                && !ComicPurity.supplemental(line)) clean.add(line);
        String text=ComicAnalysis.limit(clean.toString(),760);
        if(scene!=null) try {
            var detail=json.readTree(scene);
            var parts=new LinkedHashSet<String>();
            parts.add(detail.path("scene").asText(""));
            for(var action:detail.path("events")) parts.add(action.asText(""));
            parts.removeIf(s->s.isBlank() || ComicPurity.supplemental(s));
            if(!parts.isEmpty()) text+="\n画面："+ComicAnalysis.limit(String.join("。",parts),420);
        } catch(java.io.IOException ignored) { /* Leave malformed visual data out of the comparison. */ }
        return text.strip();
    }

    static void metrics(ObjectNode result,ObjectNode story,List<ComicEvidence.Part> sample) {
        int sentences=0;
        for(String k:List.of("summary","detailedSummary","plot","background","mainConflict"))
            for(String line:story.path(k).asText("").split("(?<=[。！？!?\\n])")) if(!line.isBlank()) sentences++;
        var sources=sample.stream().map(ComicEvidence.Part::text).toList();
        int matches=ComicRevision.anchors(story,sources);
        double repeat=ComicRevision.similarity(story.path("detailedSummary").asText(""),story.path("plot").asText(""));
        var audit=result.path("audit");
        var facts=audit.path("facts").asText("");
        var cast=audit.path("cast").asText("");
        var metrics=result.putObject("metrics").put("sentences",sentences).put("anchors",matches)
                .put("repeatPercent",Math.round(repeat*100)).put("citationCount",story.path("evidencePages").size())
                .put("selfReview",result.path("modelVersion").equals(result.path("judge")));
        if(Set.of("v4.8","v4.9").contains(result.path("version").asText())) {
            // Legacy direct API lacks the chapter ledger, so never synthesize a V4.8 score.
            metrics.put("singlePass",true);
            if(!audit.path("valid").asBoolean()) result.put("auditMissing",true);
            return;
        }
        if("v4.7".equals(result.path("version").asText())) {
            ComicQuality.comparison(result,metrics,sample);
            return;
        }
        if(facts.isEmpty() || result.path("possibleRefusal").asBoolean()) return;
        int score=switch(facts) {case "supported" -> 30; case "uncertain" -> 10; default -> 0;};
        if(cast.equals("supported") || cast.equals("absent") && story.path("characters").isEmpty()
                && story.path("relationships").isEmpty()) score+=15;
        if(!audit.path("omissions").asBoolean()) score+=15;
        if(!audit.path("mixedStories").asBoolean() && !audit.path("sceneOnly").asBoolean()
                && !audit.path("noisy").asBoolean()) score+=10;
        score+=20*matches/Math.max(1,sentences);
        if(repeat<0.84) score+=10;
        metrics.put("score",score);
    }
}
