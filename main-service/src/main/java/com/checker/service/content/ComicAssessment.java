package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.web.client.RestClientException;

import java.util.*;
import java.util.regex.Pattern;

/** Shared assessment for a book and a frozen evidence window. */
final class ComicAssessment {
    private static final List<String> FIELDS=List.of("summary","detailedSummary","plot","background","mainConflict");
    private static final List<String> ENTITIES=List.of("characters","locations","relationships");
    private static final Pattern RATING=Pattern.compile("(?i)(?<![a-z0-9])(?:R[- ]?18G?\\+?|18禁|成人向|全年龄)(?![a-z0-9])");

    static boolean place(String text) {
        return ComicClues.location(text) && !text.matches(".*(?:场景|互动|战斗|分镜|画面|情绪|角色|动作|未知|不明|未提及).*");
    }

    static boolean contains(JsonNode values,String value) {
        for(var v:values) if(value.equals(v.asText())) return true;
        return false;
    }

    private static String key(String value) {
        return ComicFeatures.clean(value).replaceAll("(?U)[\\p{P}\\s]","").toLowerCase(Locale.ROOT);
    }

    private static boolean supported(JsonNode check) {
        return "supported".equals(check.path("verdict").asText()) && !check.has("invalidReason")
                && !check.path("quote").asText("").isBlank() && check.path("weight").asDouble(1)>=1;
    }

    static void clean(ObjectNode story,ObjectNode original,List<ComicEvidence.Part> pages,ComicNarrative.Stats stats) {
        var rejected=story.putArray("excludedEntities");
        for(String key:List.of("summary","detailedSummary")) {
            if(original.path(key).asText("").strip().matches("(?is)^(?:很抱歉|对不起|抱歉|我无法|我不能|無法提供|I cannot|I can.t|I.m sorry).*"))
                story.put("possibleRefusal",true);
        }
        var search=story.putObject("searchMetadata");
        var labels=story.putArray("contentLabels");
        var text=new StringBuilder();
        for(var page:pages) {
            String ocr=page.text().split("\n画面 ",2)[0];
            for(String line:ocr.split("\\R")) {
                if(line.startsWith("存疑：") || line.startsWith("框外参考：")) continue;
                var matcher=RATING.matcher(line);
                while(matcher.find()) labels.addObject().put("page",page.pages().get(0))
                        .put("label",matcher.group()).put("source","原文标记");
                text.append(line.replaceFirst("^(原文 )?(旁白|对白|人工修订)[:：]","")).append('\n');
            }
        }
        for(String kind:ENTITIES) {
            var keep=search.putArray(kind);
            for(var item:story.path(kind)) {
                String value=item.asText();
                if(value.isBlank() || ComicPurity.placeholder(value) || ComicPurity.supplemental(value)
                        || kind.equals("characters") && !ComicClues.person(value)
                        || kind.equals("locations") && !place(value)) continue;
                if(!contains(keep,value)) keep.add(value);
            }
            for(var item:original.path(kind)) {
                String value=item.asText();
                if(contains(keep,value)) continue;
                boolean alias=false;
                if(kind.equals("characters")) for(var person:story.path("identities"))
                    if(contains(person.path("aliases"),value) || stats.v49
                            && ComicClues.baseName(value).equals(person.path("name").asText())) alias=true;
                if(!alias) rejected.addObject().put("field",kind).put("value",value)
                        .put("reason",ComicPurity.placeholder(value)?"占位符":kind.equals("locations") && !place(value)
                                ?"非具体地点":"缺少可核实的身份或关系依据");
            }
            story.set(kind,keep.deepCopy());
        }
        var terms=search.putArray("terms");
        stats.supportedTerms.forEach(terms::add);
        for(var entry:story.path("entityMentions"))
            if(Set.of("term","organization").contains(entry.path("kind").asText())) {
                String v=entry.path("value").asText();
                if(!contains(terms,v) && text.indexOf(v)>=0) terms.add(v);
            }
        for(var theme:story.path("themes")) {
            String value=theme.asText();
            if(value.length()>=2 && text.indexOf(value)>=0 && !ComicPurity.placeholder(value)
                    && !ComicPurity.supplemental(value) && !contains(terms,value)) terms.add(value);
        }
        var cleanThemes=story.arrayNode();
        for(var theme:story.path("themes")) if(contains(terms,theme.asText())) cleanThemes.add(theme);
        story.set("themes",cleanThemes);
        var events=search.putArray("events");
        for(var row:story.path("factChecks")) if(supported(row) &&
                Set.of("event","statement").contains(row.path("kind").asText()))
            if(!row.has("parts")) {
                var entry=events.addObject().put("page",row.path("page").asInt()).put("value",row.path("claim").asText())
                        .put("quote",row.path("quote").asText());
                if(row.has("citations")) entry.set("citations",row.get("citations"));
            }
        if(stats.benchmark() && !story.path("endingType").asText("").isBlank()) {
            rejected.addObject().put("field","endingType").put("value",story.path("endingType").asText())
                    .put("reason","局部评测不判断整本结局");
            story.put("endingType","");
        }
    }

    private static String family(String version) {
        return version.split(":",2)[0].replaceFirst("--(cpu|gpu)$","");
    }

    static JsonNode review(ComicEvidence ai,JsonNode story,List<ComicEvidence.Part> sample,String verifier,
                           ComicNarrative.Stats stats,Runnable pulse) {
        ObjectNode payload=JsonNodeFactory.instance.objectNode();
        for(String k:List.of("summary","plot","contentType","language","themes","characters","relationships",
                "locations","evidencePages","uncertain","storyForm","detailedSummary","background","mainConflict","endingType"))
            if(story.has(k)) payload.set(k,story.get(k));
        var judges=new LinkedHashSet<String>();
        judges.add(verifier.split(":",2)[0]);
        judges.addAll(stats.reviewers);
        String author=story.path("modelVersion").asText();
        JsonNode chosen=null;
        if(stats.v49) {
            var order=new ArrayList<>(judges);
            order.sort(Comparator.comparingInt(j->family(j).equals(family(author))?0:1));
            var distinct=new LinkedHashMap<String,String>();
            for(String j:order) distinct.putIfAbsent(family(j),j);
            judges.clear();
            judges.addAll(distinct.values());
        }
        for(String judge:judges) {
            boolean primary=judge.equals(verifier.split(":",2)[0]);
            boolean self=family(judge).equals(family(author));
            ObjectNode item=payload.objectNode().put("modelVersion",judge).put("valid",false);
            try {
                JsonNode result=stats.v49?ai.auditJoint(payload,sample,primary?null:judge,pulse):ai.auditLayers(payload,sample,primary?null:judge,pulse);
                if(result instanceof ObjectNode row) {
                    item=row.deepCopy();
                    String version=item.path("modelVersion").asText();
                    if(!judge.equals(version.split(":",2)[0]) || primary && !verifier.equals(version)
                            || !(stats.v49?"audit-3":"audit-2").equals(item.path("policy").asText())
                            || !ComicNarrative.validAudit(item,sample,version)) {
                        item.put("valid",false).withArray("invalidReasons").add("invalidResponse");
                    }
                }
            } catch(RestClientException unavailable) {
                item.withArray("invalidReasons").add("unavailable");
            }
            item.put("selfReview",self).put("primary",primary);
            stats.audits.add(item);
            if(item.path("valid").asBoolean() && (chosen==null || !self && chosen.path("selfReview").asBoolean()))
                chosen=item;
        }
        return stats.v49?ComicScore49.fuse(stats.audits):chosen;
    }

    private static int ratio(int points,int n,int total) {
        return total==0?0:Math.min(points,points*n/total);
    }

    static void assess(ObjectNode story,ObjectNode original,ObjectNode q,ComicNarrative.Stats stats,
                       List<ComicEvidence.Part> pages,String author) {
        var m=(ObjectNode)q.path("independent");
        var audit=q.path("audit");
        var warnings=q.withArray("warnings");
        var reviews=q.putArray("reviews");
        var votes=new HashSet<String>();
        int invalid=0;
        for(var row:stats.audits) {
            reviews.add(row);
            if(!row.path("valid").asBoolean()) invalid++;
            else votes.add(row.path("facts").asText()+"/"+row.path("cast").asText()+"/"+
                    row.path("mixedStories").asBoolean()+"/"+row.path("omissions").asBoolean());
        }
        int conflicts=0,reversed=0,unknown=0,invalidClaims=0,visual=0;
        var statements=new HashMap<String,Integer>();
        var events=new LinkedHashMap<String,Integer>();
        var cited=new HashSet<Integer>();
        original.path("evidencePages").forEach(page->cited.add(page.asInt()));
        for(var check:story.path("factChecks")) {
            if(check.has("invalidReason")) invalidClaims++;
            if("contradicted".equals(check.path("verdict").asText())) conflicts++;
            if("uncertain".equals(check.path("verdict").asText())) unknown++;
            if(check.path("reversed").asBoolean()) reversed++;
            if(Set.of("画面","动作").contains(check.path("source").asText())) visual++;
            if(!supported(check)) continue;
            int page=check.path("page").asInt();
            String value=key(check.path("claim").asText());
            if("event".equals(check.path("kind").asText())) events.put(value,page);
            if("statement".equals(check.path("kind").asText())) statements.put(value,page);
        }
        int total=0,backed=0,linked=0,causal=0,groundedCausal=0;
        var sentences=new LinkedHashSet<String>();
        for(String field:FIELDS) for(String piece:story.path(field).asText("").split("(?<=[。！？!?\\n])")) {
            String value=key(piece);
            if(value.isEmpty() || !sentences.add(value)) continue;
            total++;
            Integer page=statements.getOrDefault(value,events.get(value));
            boolean temporal=value.matches(".*(?:因为|因此|于是|随后|为了|导致|将会|打算|决定|之前|之后|终于|已经|即将).*");
            if(temporal) causal++;
            if(page!=null) {
                backed++;
                if(temporal) groundedCausal++;
                if(cited.contains(page)) linked++;
            }
        }
        int hits=0,expected=0;
        var targets=m.putArray("referenceResults");
        if(stats.references!=null && !stats.references.isEmpty()) {
            for(var ref:stats.references) {
                boolean hit=sentences.stream().anyMatch(s->ref.terms().stream().allMatch(x->s.contains(key(x)))
                        && Objects.equals(statements.getOrDefault(s,events.get(s)),ref.page()));
                targets.addObject().put("page",ref.page()).put("matched",hit);
                if(hit) hits++;
                expected++;
            }
        } else {
            for(var e:events.entrySet()) {
                if(sentences.stream().anyMatch(s->Objects.equals(statements.getOrDefault(s,events.get(s)),e.getValue())
                        && (s.contains(e.getKey()) || ComicRevision.similarity(s,e.getKey())>=0.45))) hits++;
                expected++;
            }
        }
        int entities=0;
        for(String field:ENTITIES) entities+=original.path(field).size();
        int dropped=story.path("excludedEntities").size();
        int facts=ratio(30,backed,total);
        int coverage=ratio(20,hits,expected);
        String cast=audit.path("cast").asText();
        boolean hasCast=!story.path("characters").isEmpty() || !story.path("relationships").isEmpty();
        int people=switch(cast) {
            case "supported" -> 20;
            case "absent" -> hasCast || entities>0?0:20;
            case "uncertain" -> 5;
            default -> 0;
        };
        int sequence=causal>0?ratio(10,groundedCausal,causal):backed==total && total>0?10:0;
        if(audit.path("mixedStories").asBoolean() || reversed>0 || conflicts>0) sequence=0;
        int metadata=entities+dropped==0?(hasCast?0:10):Math.max(0,10-10*dropped/Math.max(1,entities));
        int quotes=ratio(5,linked,total);
        int repeat=(int)Math.round(100*ComicRevision.similarity(original.path("plot").asText(""),
                original.path("detailedSummary").asText("")));
        int readable=repeat>=84 || m.path("duplicates").asInt()>0 || !story.path("incompleteFields").isEmpty()?0:5;
        if(audit.path("omissions").asBoolean()) coverage=Math.min(coverage,10);
        m.putObject("points").put("facts",facts).put("coverage",coverage).put("cast",people)
                .put("sequence",sequence).put("metadata",metadata).put("citations",quotes).put("readability",readable);
        int score=facts+coverage+people+sequence+metadata+quotes+readable;
        boolean self=audit.path("selfReview").asBoolean();
        int ceiling=self?69:100;
        if(repeat>=84 || votes.size()>1 || dropped>0 || "uncertain".equals(cast)
                || "uncertain".equals(audit.path("facts").asText()) || audit.path("sceneOnly").asBoolean()
                || audit.path("mixedStories").asBoolean() || backed==0 || hits==0) ceiling=Math.min(ceiling,59);
        if(conflicts>0 || "contradicted".equals(cast) || "contradicted".equals(audit.path("facts").asText()))
            ceiling=Math.min(ceiling,39);
        if(reversed>0 || contains(audit.path("issues"),"roleReversal")) ceiling=29;
        m.remove("modelScore");
        m.put("generator",author).put("evidencePages",pages.size());
        m.put("backed",backed).put("sentences",total).put("linked",linked).put("citedPages",cited.size())
                .put("matchedEvents",hits).put("expectedEvents",expected).put("referenceMode",!targets.isEmpty())
                .put("invalidReviews",invalid).put("disagreement",votes.size()>1).put("invalidClaims",invalidClaims)
                .put("selfReview",self).put("repeatPercent",repeat).put("contradictions",conflicts)
                .put("insufficient",unknown).put("visualClaims",visual).put("reversed",reversed).put("ceiling",ceiling);
        if(invalid>0 || invalidClaims>0) warnings.add("部分核验偏离事实或无效，已隔离并保留记录");
        if(votes.size()>1) warnings.add("有效核验意见有分歧，请对照原页人工复核");
        if(self) warnings.add("仅有同模型自评");
        if(hits==0) warnings.add("没有可确认的关键事件命中，请复核分段和成稿");
        if(dropped>0) warnings.add("未核实的实体或结局已排除，请检查分层结果");
        if(reversed>0) warnings.add("发现人物方向颠倒");
        if(!audit.path("valid").asBoolean() || story.path("fallback").asBoolean()
                || stats.fallbacks>0 || story.path("possibleRefusal").asBoolean()) {
            q.putNull("score");
            m.putNull("score");
            warnings.add("缺少有效核验或使用了降级草稿，本次不评分");
        } else {
            q.put("score",Math.min(ceiling,score));
            m.put("score",Math.min(ceiling,score));
        }
        q.put("requiresReview",!warnings.isEmpty() || q.path("score").asInt()<65);
    }
}
