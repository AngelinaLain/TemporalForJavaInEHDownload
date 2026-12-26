package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Pattern;

/** Independent references are selected before generation. Scores always expose the available denominator. */
final class ComicScore49 {
    private static final Pattern ACTION=Pattern.compile("出发|到达|抵达|离开|逃离|返回|发现|找到|遇到|救下|帮助|拒绝|保护|请求|决定|寻找|阻止|答应|失去|成为|变成|适应|恢复|醒来|到站|宣布|告别|交给|承认|告知|约定|发生|出现|消失");
    private static final Pattern TEMPORAL=Pattern.compile("因此|因为|于是|随后|之后|先前|后来|结果|导致|已经|即将|决定|将会|打算|准备|希望");
    private static final Pattern NAME=Pattern.compile("(?:^|[，。！？、\\s]|我叫|我是)([\\p{IsHan}ァ-ヶ·]{2,8}?)(?:君|先生|小姐|大人|老师|同学|さん|ちゃん)(?=[，。！？、…\\s]|$)");
    private static final List<String> FIELDS=List.of("summary","plot","detailedSummary","background","mainConflict");
    private static String key(String value) {
        return ComicFeatures.clean(value).replaceAll("(?U)[\\p{P}\\s]","").toLowerCase(Locale.ROOT);
    }

    static List<ComicBenchmarks.Reference> baseline(List<ComicEvidence.Part> pages) {
        var refs=new LinkedHashSet<ComicBenchmarks.Reference>();
        for(var page:pages) {
            if(page.pages().size()!=1) continue;
            int n=page.pages().get(0),count=0;
            for(String line:page.text().split("\n画面 ",2)[0].split("\\R")) {
                String s=line.replaceFirst("^原文 ","");
                if(!s.matches("^(旁白|对白|人工修订)[:：].*") || ComicPurity.supplemental(s)) continue;
                String clean=s.substring(s.indexOf('：')>=0?s.indexOf('：')+1:s.indexOf(':')+1);
                if(key(clean).length()<4 || clean.matches(".*(?:吗|么|难道|或许|可能|[?？]).*")) continue;
                var action=ACTION.matcher(clean);
                if(!action.find()) continue;
                String term=action.group();
                if(clean.matches(".*(?:没有|不会|不能|不曾|并未|不要|没|未)"+term+".*")) continue;
                var name=NAME.matcher(clean);
                var terms=new ArrayList<String>();
                terms.add(term);
                if(name.find() && ComicClues.person(name.group(1))) terms.add(name.group(1));
                if(refs.add(new ComicBenchmarks.Reference(n,terms)) && ++count>=3) break;
            }
        }
        return List.copyOf(refs);
    }

    static JsonNode fuse(List<JsonNode> audits) {
        var valid=audits.stream().filter(r->r.path("valid").asBoolean()).toList();
        if(valid.isEmpty()) return null;
        var out=JsonNodeFactory.instance.objectNode().put("valid",true).put("modelVersion","fusion")
                .put("selfReview",valid.stream().allMatch(r->r.path("selfReview").asBoolean())).put("voters",valid.size());
        var votes=out.putObject("votes");
        boolean split=false;
        for(String field:List.of("facts","cast","noisy","omissions","sceneOnly","mixedStories")) {
            var counts=new TreeMap<String,Integer>();
            for(var row:valid) counts.merge(row.path(field).asText(),1,Integer::sum);
            var byValue=votes.putObject(field);
            counts.forEach(byValue::put);
            split|=counts.size()>1;
            String result=counts.entrySet().stream().filter(e->2*e.getValue()>valid.size())
                    .map(Map.Entry::getKey).findFirst().orElse("uncertain");
            if(field.equals("facts") || field.equals("cast")) out.put(field,result);
            else if(result.equals("uncertain")) out.putNull(field);
            else out.put(field,Boolean.parseBoolean(result));
        }
        var refs=new TreeSet<Integer>();
        var issues=new TreeSet<String>();
        for(var audit:valid) {
            audit.path("evidencePages").forEach(p->refs.add(p.asInt()));
            audit.path("issues").forEach(v->issues.add(v.asText()));
        }
        var cited=out.putArray("evidencePages");
        refs.forEach(cited::add);
        var flags=out.putArray("issues");
        issues.forEach(flags::add);
        out.put("disagreement",split);
        out.put("reason",valid.size()==1?"仅有一份有效核验意见。":valid.size()+" 份有效意见"+(split?"存在分歧，无过半结论的项目留待复核。":"结论一致。"));
        return out;
    }

    private static boolean trusted(JsonNode r) {
        return "supported".equals(r.path("verdict").asText()) && !r.has("invalidReason")
                && r.path("weight").asDouble()>=1 && !r.path("citations").isEmpty();
    }

    private static int ratio(int max,int hits,int total) {
        return total==0?-1:(int)Math.round(max*Math.min(total,hits)/(double)total);
    }

    private static void component(ObjectNode points,String k,int value) {
        if(value<0) points.putNull(k);
        else points.put(k,value);
    }

    private static Set<Integer> cited(JsonNode row) {
        var refs=new TreeSet<Integer>();
        row.path("citations").forEach(q->refs.add(q.path("page").asInt()));
        return refs;
    }

    private static void search(ObjectNode m,JsonNode story,List<ComicEvidence.Part> pages) {
        var data=story.path("searchMetadata");
        var expected=new TreeSet<String>();
        for(var p:pages) for(String raw:p.text().split("\n画面 ",2)[0].split("\\R")) {
            String line=raw.replaceFirst("^(?:原文 )?(?:旁白|对白|人工修订)[:：]","");
            if(line.startsWith("存疑：") || line.startsWith("框外参考：") || ComicPurity.supplemental(line)) continue;
            var matcher=NAME.matcher(line);
            while(matcher.find()) if(ComicClues.person(matcher.group(1))) expected.add(matcher.group(1));
        }
        var names=new HashSet<String>();
        data.path("characters").forEach(v->names.add(v.asText()));
        for(var row:story.path("identities")) if(names.contains(row.path("name").asText()))
            row.path("aliases").forEach(a->names.add(ComicClues.baseName(a.asText())));
        var missing=new TreeSet<>(expected);
        missing.removeAll(names);
        int found=expected.size()-missing.size();
        var report=m.putObject("search").put("entities",data.path("characters").size())
                .put("events",data.path("events").size()).put("terms",data.path("terms").size())
                .put("expected",expected.size()).put("found",found);
        component(report,"recall",ratio(100,found,expected.size()));
        var omitted=report.putArray("missing");
        missing.forEach(omitted::add);
        report.put("status",!data.path("events").isEmpty()?"events":
                data.path("characters").size()+data.path("terms").size()+data.path("locations").size()>0?"entities":"empty");
    }

    static void assess(ObjectNode story,ObjectNode original,ObjectNode q,ComicNarrative.Stats stats,
                       List<ComicEvidence.Part> pages,String author) {
        var m=q.putObject("independent").put("generator",author).put("pages",pages.size())
                .put("assessmentMode",stats.assessmentMode).put("cacheHits",stats.cacheHits)
                .put("localChecks",stats.localChecks).put("submitted",stats.submitted)
                .put("anchors",q.path("evidenceAnchors").asInt());
        var audit=q.path("audit");
        var warnings=q.withArray("warnings");
        var reviews=q.putArray("reviews");
        stats.audits.forEach(reviews::add);
        long invalid=stats.audits.stream().filter(r->!r.path("valid").asBoolean()).count();
        boolean self=audit.path("selfReview").asBoolean(),split=audit.path("disagreement").asBoolean();
        m.put("selfReview",self).put("disagreement",split).put("invalidReviews",invalid);
        var accepted=new LinkedHashMap<String,Set<Integer>>();
        var contradict=new HashSet<String>();
        int missing=0,failed=0,visual=0,reversed=0,conflicts=0;
        var eventPages=new TreeSet<Integer>();
        var unavailable=new HashSet<String>();
        for(var r:story.path("factChecks")) {
            if(r.has("parts") || "character".equals(r.path("kind").asText())) continue;
            String value=key(r.path("claim").asText());
            if(r.has("invalidReason")) {
                failed++;
                unavailable.add(value);
            } else if("contradicted".equals(r.path("verdict").asText())) {
                conflicts++;
                contradict.add(value);
                if(r.path("reversed").asBoolean()) reversed++;
            } else if(trusted(r)) {
                if("event".equals(r.path("kind").asText())) eventPages.addAll(cited(r));
                if(Set.of("event","statement").contains(r.path("kind").asText()))
                    accepted.computeIfAbsent(value,x->new TreeSet<>()).addAll(cited(r));
            } else if(r.path("weight").asDouble()==0.45) visual++;
            else missing++;
        }
        var originalPages=new TreeSet<Integer>();
        original.path("evidencePages").forEach(n->originalPages.add(n.asInt()));
        var statements=new LinkedHashSet<String>();
        for(String k:FIELDS) for(String line:story.path(k).asText("").split("(?<=[。！？!?\\n])"))
            for(String atom:ComicJoint.split(line)) if(!key(atom).isEmpty()) statements.add(key(atom));
        int supported=0,wrong=0,linked=0,sequence=0,sequenceTotal=0;
        for(String s:statements) {
            boolean ok=accepted.containsKey(s) && !contradict.contains(s);
            if(ok) {
                supported++;
                if(originalPages.containsAll(accepted.get(s))) linked++;
            } else if(contradict.contains(s)) wrong++;
            if(TEMPORAL.matcher(s).find() && (ok || contradict.contains(s))) {
                sequenceTotal++;
                if(ok) sequence++;
            }
        }
        var references=stats.references!=null && !stats.references.isEmpty()?stats.references:stats.baseline;
        int hits=0,measured=0;
        var matches=m.putArray("referenceResults");
        for(var ref:references) {
            var candidates=statements.stream().filter(s->ref.terms().stream().allMatch(x->s.contains(key(x)))).toList();
            boolean hit=candidates.stream().anyMatch(s->!contradict.contains(s) &&
                    accepted.getOrDefault(s,Set.of()).contains(ref.page()));
            boolean unresolved=!hit && !candidates.isEmpty() && candidates.stream().anyMatch(s->!contradict.contains(s)
                    && (!accepted.containsKey(s) || unavailable.contains(s)));
            var match=matches.addObject().put("page",ref.page()).put("matched",hit)
                    .put("status",hit?"hit":unresolved?"uncertain":"miss");
            var terms=match.putArray("terms");
            ref.terms().forEach(terms::add);
            if(hit) hits++;
            if(!unresolved) measured++;
        }
        m.put("matchedEvents",hits).put("expectedEvents",references.size()).put("measuredEvents",measured)
                .put("referenceMode",stats.references!=null && !stats.references.isEmpty())
                .put("invalidClaims",failed).put("visualClaims",visual).put("insufficient",missing)
                .put("reversed",reversed).put("contradictions",conflicts).put("conflicts",conflicts)
                .put("eventPages",eventPages.size()).put("backed",supported).put("linked",linked)
                .put("sentences",statements.size()).put("wrong",wrong).put("undetermined",statements.size()-supported-wrong);
        component(m,"evidenceCoverage",ratio(100,supported+wrong,statements.size()));
        int duplicates=0;
        for(var fix:story.path("repairs")) if("duplicate".equals(fix.path("reason").asText())) duplicates++;
        int repeat=(int)Math.round(100*ComicRevision.similarity(original.path("plot").asText(""),
                original.path("detailedSummary").asText("")));
        m.put("repeatPercent",repeat).put("duplicates",duplicates);
        search(m,story,pages);
        var points=m.putObject("points");
        String facts=audit.path("facts").asText(),cast=audit.path("cast").asText();
        int accuracy=ratio(30,supported,supported+wrong);
        if(facts.equals("contradicted")) accuracy=0;
        component(points,"facts",accuracy);
        component(points,"coverage",ratio(20,hits,measured));
        component(points,"cast",cast.equals("supported")?20:cast.equals("contradicted")?0:-1);
        component(points,"sequence",audit.path("mixedStories").asBoolean() || reversed>0?0:ratio(10,sequence,sequenceTotal));
        int entities=original.path("characters").size()+original.path("locations").size()+original.path("relationships").size();
        int bad=0;
        for(var item:story.path("excludedEntities")) if(!"endingType".equals(item.path("field").asText())) bad++;
        component(points,"metadata",ratio(10,Math.max(0,entities-bad),entities));
        component(points,"citations",ratio(5,linked,supported));
        component(points,"readability",repeat>=84 || duplicates>0 || !story.path("incompleteFields").isEmpty()?0:5);
        int earned=0,available=0;
        for(var spec:Map.of("facts",30,"coverage",20,"cast",20,"sequence",10,"metadata",10,"citations",5,"readability",5).entrySet()) {
            if(points.path(spec.getKey()).isNumber()) {
                available+=spec.getValue();
                earned+=points.path(spec.getKey()).asInt();
            }
        }
        int ceiling=self?69:100;
        if(split || facts.equals("uncertain") || supported*2<statements.size() || repeat>=84
                || audit.path("omissions").asBoolean() || audit.path("sceneOnly").asBoolean()) ceiling=Math.min(59,ceiling);
        if(conflicts>0 || facts.equals("contradicted") || cast.equals("contradicted")) ceiling=Math.min(ceiling,39);
        if(reversed>0 || ComicAssessment.contains(audit.path("issues"),"roleReversal")) ceiling=29;
        m.put("availablePoints",available).put("earnedPoints",earned).put("ceiling",ceiling);
        if(split) warnings.add("核验意见有分歧，未取得多数的项目不作明确结论");
        if(invalid+failed>0) warnings.add("存在隔离意见、无效引文或核验失败，请查看记录");
        if(self) warnings.add("仅有同模型自评");
        if(measured==0) warnings.add("缺少可评估事件，事件覆盖不计分");
        if(m.at("/search/events").asInt()==0) warnings.add("没有带原文证据的检索事件");
        if(!story.path("missingEvidence").isEmpty()) warnings.add("缺少独立可信事件，部分字段无法重建");
        if(!audit.path("valid").asBoolean() || stats.fallbacks>0 || story.path("fallback").asBoolean()
                || story.path("possibleRefusal").asBoolean() || available<50 || supported+wrong==0) {
            q.putNull("score");
            m.putNull("score");
            warnings.add("没有有效核验、可判定成稿事实或可评分权重不足 50 分，保留分项");
        } else {
            int score=Math.min(ceiling,ratio(100,earned,available));
            m.put("score",score);
            q.put("score",score);
        }
        q.put("requiresReview",!warnings.isEmpty() || q.path("score").asInt()<65);
    }
}
