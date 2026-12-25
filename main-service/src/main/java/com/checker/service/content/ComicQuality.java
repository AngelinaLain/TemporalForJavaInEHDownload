package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

/** Word overlap routes claims for checking but carries no points. */
final class ComicQuality {
    private static String family(String version) {
        return version.split(":",2)[0].replaceFirst("--(cpu|gpu)$","");
    }

    static void review(ObjectNode story,ObjectNode quality,String author,String judge) {
        var m=(ObjectNode)quality.path("independent");
        int conflicts=0,missing=0,reversed=0,visual=0;
        for(var row:story.path("factChecks")) {
            switch(row.path("verdict").asText()) {
                case "contradicted" -> conflicts++;
                case "uncertain" -> missing++;
            }
            if(row.path("reversed").asBoolean()) reversed++;
            if(Set.of("画面","动作").contains(row.path("source").asText())) visual++;
        }
        m.put("contradictions",conflicts).put("insufficient",missing).put("reversed",reversed)
                .put("visualClaims",visual).put("selfReview",family(author).equals(family(judge)));
        int coverage=30*m.path("supported").asInt()/Math.max(1,m.path("claims").asInt())
                +45*m.path("backed").asInt()/Math.max(1,m.path("sentences").asInt())
                +25*m.path("eventPages").asInt()/Math.max(1,m.path("pages").asInt());
        m.put("score",coverage);
        if(coverage<65) quality.withArray("warnings").add("独立证据覆盖不足，纯画面事件未计入正文支持度");
        if(quality.hasNonNull("score")) {
            int score=Math.min(m.path("modelScore").asInt(),coverage);
            score-=Math.min(20,m.path("duplicates").asInt()*5)+(m.path("formMismatch").asBoolean()?10:0);
            if(conflicts>0) score=Math.min(49,score);
            if(reversed>0) score=Math.min(29,score);
            quality.put("score",limit(m,quality.path("audit"),score));
        }
        var warnings=quality.withArray("warnings");
        if(m.path("selfReview").asBoolean()) warnings.add("同模型自评，不能作为独立核验");
        if(reversed>0) warnings.add("原文与生成内容的人物关系方向相反，请核对主语和对象");
        if(missing>0) warnings.add("部分断言缺乏充分证据，已与明确冲突分开统计");
        if(!quality.at("/audit/issues").isEmpty()) warnings.add("复核发现方向、实体、重复或判断一致性问题，请查看诊断");
        if(!warnings.isEmpty() || quality.path("score").asInt()<65) quality.put("requiresReview",true);
    }

    static void comparison(ObjectNode result,ObjectNode m,List<ComicEvidence.Part> sample) {
        var audit=result.path("audit");
        m.put("selfReview",family(result.path("modelVersion").asText()).equals(family(result.path("judge").asText())));
        var cited=new HashSet<Integer>();
        for(var page:result.at("/story/evidencePages")) cited.add(page.asInt());
        long count=sample.stream().filter(p->cited.contains(p.pages().get(0))).count();
        m.put("citedPages",count).put("pages",sample.size());
        if(!audit.hasNonNull("facts") || result.path("possibleRefusal").asBoolean()) return;
        int score=switch(audit.path("facts").asText()) {
            case "supported" -> 40;
            case "uncertain" -> 15;
            default -> 0;
        };
        String cast=audit.path("cast").asText();
        if(cast.equals("supported") || cast.equals("absent") && result.at("/story/characters").isEmpty()
                && result.at("/story/relationships").isEmpty()) score+=15;
        if(!audit.path("omissions").asBoolean()) score+=15;
        if(!audit.path("mixedStories").asBoolean() && !audit.path("sceneOnly").asBoolean()
                && !audit.path("noisy").asBoolean()) score+=10;
        score+=20*count/Math.max(1,sample.size());
        m.put("score",limit(m,audit,score));
    }

    private static int limit(ObjectNode m,JsonNode audit,int score) {
        int cap=100;
        if(m.path("selfReview").asBoolean()) cap=69;
        if(m.path("repeatPercent").asInt()>=84 || m.path("auditEcho").asBoolean()) cap=Math.min(cap,59);
        for(String key:List.of("facts","cast")) cap=Math.min(cap,switch(audit.path(key).asText()) {
            case "contradicted" -> 39;
            case "uncertain" -> 59;
            default -> 100;
        });
        for(var issue:audit.path("issues")) cap=Math.min(cap,switch(issue.asText()) {
            case "roleReversal" -> 29;
            case "inconsistentAudit","placeholder" -> 49;
            default -> 59;
        });
        m.put("ceiling",cap);
        return Math.max(0,Math.min(cap,score));
    }
}
