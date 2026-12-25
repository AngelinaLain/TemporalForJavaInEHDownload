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

    record Sample(String fingerprint,List<ComicEvidence.Part> parts) {}

    public ObjectNode run(Request request) {
        return execute(request,prepare(request));
    }

    Sample prepare(Request request) {
        if(request.gid<=0 || request.page<1 || request.model==null ||
                !request.model.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,94}--(cpu|gpu)"))
            throw new IllegalArgumentException("请输入有效画廊、起始页和模型");
        var sample=db.query("""
                SELECT e.page_no,e.dialogue,e.scene FROM eh_comic_v4_evidence e
                JOIN eh_comic_content c ON c.run_id=e.run_id AND c.gid=e.gid
                WHERE c.gid=? AND e.included=1 AND e.page_no>=? AND e.page_no<?
                ORDER BY e.page_no LIMIT 5
                """,(rs,i)->new ComicEvidence.Part(List.of(rs.getInt(1)),
                segment(rs.getString(2),rs.getString(3))),request.gid,request.page,(long)request.page+5)
                .stream().filter(p->!p.text().isBlank()).toList();
        if(sample.isEmpty()) throw new IllegalArgumentException("这五页没有可用的 V4 正文证据，请更换页段或画廊");
        String fingerprint;
        try {
            fingerprint=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(sample).getBytes(StandardCharsets.UTF_8)));
        } catch(java.io.IOException | NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        if(request.fingerprint!=null && !fingerprint.equals(request.fingerprint))
            throw new IllegalArgumentException("证据已变化，请重新开始整组评测");
        return new Sample(fingerprint,sample);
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
