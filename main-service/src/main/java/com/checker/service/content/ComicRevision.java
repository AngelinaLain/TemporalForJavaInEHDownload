package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

/** Deterministic revision and diagnostics. Only exact already-verified actions may replace a contradiction. */
final class ComicRevision {
    private static final List<String> FIELDS=List.of("detailedSummary","summary","plot","background","mainConflict");

    private static String key(String s) {
        return ComicFeatures.clean(s).replaceAll("(?U)[\\p{P}\\s]","").toLowerCase(Locale.ROOT);
    }

    private static Set<String> grams(String s) {
        var g=new HashSet<String>();
        for(int i=1;i<s.length();i++) g.add(s.substring(i-1,i+1));
        return g;
    }

    static double similarity(String a,String b) {
        String x=key(a), y=key(b);
        if(x.isEmpty() || y.isEmpty()) return 0;
        if(x.equals(y)) return 1;
        var left=grams(x);
        var right=grams(y);
        int total=left.size()+right.size();
        left.retainAll(right);
        return total==0?0:2.0*left.size()/total;
    }

    private static String sentence(String value) {
        return value.matches(".*[。！？!?]$")?value:value+"。";
    }

    private static String outline(List<ObjectNode> events,int limit,int count) {
        var lines=new LinkedHashSet<String>();
        int size=0;
        for(int i:ComicAnalysis.sample(events.size(),count)) {
            var e=events.get(i-1);
            String line=sentence(e.path("action").asText());
            if(size+line.length()<=limit && lines.add(line)) size+=line.length();
        }
        return String.join("",lines);
    }

    static void repair(ObjectNode story,Collection<ObjectNode> checks,List<ObjectNode> events) {
        var log=story.putArray("repairs");
        var bad=new HashMap<String,Integer>();
        for(var row:checks) if("statement".equals(row.path("kind").asText())
                && "contradicted".equals(row.path("verdict").asText()))
            bad.put(key(row.path("claim").asText()),row.path("page").asInt());
        var safe=events.stream().filter(e->!e.path("visualOnly").asBoolean()).filter(e->!bad.containsKey(key(e.path("action").asText())))
                .sorted(Comparator.comparingInt(e->e.path("page").asInt())).toList();
        var kept=new ArrayList<String>();
        for(String field:FIELDS) {
            String original=story.path(field).asText("");
            boolean required=field.equals("summary") || field.equals("detailedSummary");
            var parts=new LinkedHashSet<String>();
            for(String piece:original.split("(?<=[。！？!?\\n])")) {
                if(piece.isBlank()) continue;
                Integer page=bad.get(key(piece));
                if(page==null) { parts.add(piece); continue; }
                String replacement=required?safe.stream().filter(e->e.path("page").asInt()==page)
                        .map(e->sentence(e.path("action").asText())).findFirst().orElse(""):"";
                if(!replacement.isBlank()) parts.add(replacement);
                log.addObject().put("field",field).put("reason","conflict").put("page",page)
                        .put("original",piece).put("replacement",replacement);
            }
            int limit=field.equals("summary")?500:1800;
            String result=String.join("",parts).strip();
            if(required && (result.isBlank() || result.length()>limit)) {
                result=outline(safe,limit,field.equals("summary")?1:6);
                if(result.isBlank()) {
                    result="缺少可核实的剧情，请核对原页。";
                    story.put("fallback",true).put("fallbackReason","冲突内容已隔离，缺少可替代事件");
                }
            }
            if(!parts.isEmpty() && duplicate(kept,result)) {
                String shorter=switch(field) {
                    case "plot" -> outline(safe,400,3);
                    case "summary" -> outline(safe,240,1);
                    default -> "";
                };
                if(duplicate(kept,shorter)) shorter="";
                String revised=required && shorter.isBlank()?result:shorter;
                log.addObject().put("field",field).put("reason","duplicate").put("original",result)
                        .put("replacement",revised).put("unresolved",result.equals(revised));
                result=revised;
            }
            story.put(field,result);
            if(!result.isBlank()) kept.add(result);
        }
    }

    static void rebuild(ObjectNode story,Collection<ObjectNode> checks) {
        var trusted=checks.stream().filter(row->"supported".equals(row.path("verdict").asText())
                && Set.of("event","statement").contains(row.path("kind").asText()) && !row.has("parts")
                && !row.has("invalidReason") && row.path("weight").asDouble(0)>=1
                && !row.path("citations").isEmpty()).sorted(Comparator.comparingInt(r->r.path("page").asInt())).toList();
        var used=new ArrayList<String>();
        for(String k:List.of("detailedSummary","summary","plot")) {
            String text=story.path(k).asText("");
            if(!text.isBlank() && !duplicate(used,text)) { used.add(text); continue; }
            var result=new ArrayList<String>();
            var pages=new TreeSet<Integer>();
            int max=k.equals("summary")?240:k.equals("plot")?400:1000;
            for(var row:trusted) {
                String value=sentence(row.path("claim").asText().strip());
                if(value.length()<5 || duplicate(used,value) || duplicate(result,value)
                        || String.join("",result).length()+value.length()>max) continue;
                result.add(value);
                for(var ref:row.path("citations")) pages.add(ref.path("page").asInt());
                if(k.equals("summary") || result.size()>=4) break;
            }
            String replacement=String.join("",result);
            if(!replacement.isBlank() && !duplicate(used,replacement)) {
                story.put(k,replacement);
                var log=story.withArray("repairs").addObject().put("field",k).put("reason","rebuild")
                        .put("original",text).put("replacement",replacement);
                var refs=log.putArray("evidencePages");
                pages.forEach(refs::add);
                used.add(replacement);
            } else {
                if(k.equals("plot")) story.put(k,"");
                story.withArray("missingEvidence").add(k);
            }
        }
    }

    private static boolean duplicate(List<String> kept,String value) {
        return key(value).length()>=6 && kept.stream().anyMatch(s->similarity(s,value)>=0.84);
    }

    // Independent source overlap is a diagnostic, never a verdict on the meaning of a sentence.
    static int anchors(ObjectNode story,Collection<String> originals) {
        var sources=originals.stream().map(text->grams(key(text.replaceAll("(?m)^(对白|旁白|画面|动作|人工修订)[:：]","")))).toList();
        int hits=0;
        for(String field:FIELDS) for(String piece:story.path(field).asText("").split("(?<=[。！？!?\\n])")) {
            var words=grams(key(piece));
            if(words.isEmpty()) continue;
            int needed=Math.max(Math.min(2,words.size()),(int)Math.ceil(words.size()*0.35));
            if(sources.stream().anyMatch(src->words.stream().filter(src::contains).limit(needed).count()>=needed)) hits++;
        }
        return hits;
    }

    static void assess(ObjectNode story,ObjectNode q,int pages) {
        var warnings=q.withArray("warnings");
        var independent=q.putObject("independent");
        int total=0,ok=0,conflicts=0,duplicates=0;
        var covered=new TreeSet<Integer>();
        var confirmed=new HashSet<String>();
        for(var row:story.path("factChecks")) {
            if(!Set.of("event","statement","relationship").contains(row.path("kind").asText())) continue;
            total++;
            if("supported".equals(row.path("verdict").asText()) && row.path("weight").asDouble(1)>=1) {
                ok++;
                confirmed.add(key(row.path("claim").asText()));
                if("event".equals(row.path("kind").asText())) covered.add(row.path("page").asInt());
            }
        }
        int sentences=0,backed=0;
        for(String field:FIELDS) for(String piece:story.path(field).asText("").split("(?<=[。！？!?\\n])")) {
            if(piece.isBlank()) continue;
            sentences++;
            if(confirmed.contains(key(piece))) backed++;
        }
        for(var fix:story.path("repairs")) {
            if("conflict".equals(fix.path("reason").asText())) conflicts++;
            else duplicates++;
        }
        var reasons=new ArrayList<String>();
        boolean echo=false;
        if(q.get("audit") instanceof ObjectNode audit) {
            for(String part:audit.path("reason").asText().split("(?<=[。！？!?；;\\n])")) {
                if(part.isBlank()) continue;
                if(reasons.stream().anyMatch(s->similarity(s,part)>=0.85)) echo=true;
                else reasons.add(part);
            }
            String reason=String.join("",reasons);
            String reduced=reason.replaceAll("(.{6,60}?)\\1+","$1");
            if(!reduced.equals(reason)) echo=true;
            if(echo) audit.put("reason",reduced);
        }
        String type=story.path("contentType").asText(), form=story.path("storyForm").asText();
        boolean mismatch=type.matches(".*(?:合集|短篇集|多篇).*") && !"collection".equals(form)
                || type.matches(".*(?:单篇|单一故事).*") && "collection".equals(form);
        int anchors=q.path("evidenceAnchors").asInt();
        int score=25*ok/Math.max(total,1)+25*backed/Math.max(sentences,1)+25*covered.size()/Math.max(pages,1)
                +25*anchors/Math.max(sentences,1);
        score=Math.max(0,score-(mismatch?10:0)-Math.min(10,duplicates*3));
        independent.put("anchors",anchors).put("score",score).put("eventPages",covered.size()).put("pages",pages)
                .put("supported",ok).put("claims",total).put("backed",backed).put("sentences",sentences)
                .put("conflicts",conflicts).put("duplicates",duplicates).put("auditEcho",echo).put("formMismatch",mismatch);
        if(echo) warnings.add("复核理由重复，已去重并降低模型评分权重");
        if(mismatch) warnings.add("作品类型与分篇判断不一致");
        if(conflicts>0) warnings.add("已替换或隔离冲突句，请核对修订记录");
        if(duplicates>0) warnings.add("多个字段高度重复，已按可用事件压缩，请检查简述与详述");
        if(score<65 || sentences>backed) warnings.add("原页事件覆盖或成稿依据不足，建议逐句核对");
        if(q.hasNonNull("score")) {
            int model=q.path("score").asInt();
            independent.put("modelScore",model);
            int weight=echo || "uncertain".equals(q.at("/audit/facts").asText())?15:35;
            q.put("score",Math.min(score,(score*(100-weight)+model*weight)/100));
        }
        if(!warnings.isEmpty()) q.put("requiresReview",true);
    }
}
