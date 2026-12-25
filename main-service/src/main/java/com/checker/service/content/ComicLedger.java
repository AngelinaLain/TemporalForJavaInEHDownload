package com.checker.service.content;

import com.checker.service.content.ComicEvidence.Part;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import org.springframework.web.client.RestClientException;

import java.util.*;
import java.util.regex.Pattern;

import static com.checker.service.content.ComicAnalysis.limit;

/** Per-run evidence. Keep an identity scoped to an explicitly titled story, never to a five-page window. */
final class ComicLedger {
    private record Identity(int start,String name) {}
    private record Claim(int id,int page,String kind,String claim,String evidence) {}
    private static final Pattern INTRO=Pattern.compile("(?:我的名字叫|我叫|我名叫|名字是|私の名前は)([\\p{IsHan}ぁ-んァ-ヶ·]{2,9})(?:[！!。,.，、\\s]|$)");
    private final NavigableSet<Integer> boundaries=new TreeSet<>(Set.of(0));
    private final Map<Identity,SortedSet<Integer>> cast=new LinkedHashMap<>();
    private final Map<Integer,String> pages=new TreeMap<>();
    private final Map<Integer,String> words=new TreeMap<>();
    private final LinkedHashMap<String,ObjectNode> checks=new LinkedHashMap<>();
    private final List<ObjectNode> timeline=new ArrayList<>();
    private final ObjectMapper json;
    private final ComicEvidence ai;
    private final String model;
    private final Runnable pulse;
    private int unavailable, suppressed;

    ComicLedger(ObjectMapper json,ComicEvidence ai,List<Part> pages,String model,Runnable pulse) {
        this.json=json;
        this.ai=ai;
        this.model=model;
        this.pulse=pulse;
        for(var p:pages) {
            int n=p.pages().get(0);
            String[] parts=p.text().split("\\n画面 ",2);
            StringBuilder lines=new StringBuilder();
            for(String line:parts[0].replaceFirst("^原文 ","").split("\\R")) {
                if(line.startsWith("存疑：") || ComicPurity.supplemental(line)) continue;
                lines.append(line).append('\n');
            }
            words.put(n,lines.toString().strip());
            if(parts.length>1) try {
                JsonNode scene=json.readTree(parts[1]);
                if(scene!=null) {
                    String s=ComicPurity.narrativeText(scene.path("scene").asText(""));
                    if(!s.isBlank()) lines.append("画面：").append(s).append('\n');
                    for(var event:scene.path("events")) if(!ComicPurity.supplemental(event.asText()))
                        lines.append("动作：").append(event.asText()).append('\n');
                }
            } catch(java.io.IOException ignored) { /* truncated scene cannot ground a claim */ }
            this.pages.put(n,lines.toString().strip());
        }
    }

    private static String norm(String value) {
        return ComicFeatures.clean(value).replaceAll("(?U)\\s+","").toLowerCase(Locale.ROOT);
    }

    private static boolean named(String name) {
        return name.length()>=2 && name.length()<=24 && !ComicPurity.placeholder(name)
                && !ComicPurity.supplemental(name)
                && !name.matches("(?i)(?:[男女]性?|[男女]主角|主角|对方|两人|大家|人物|角色|男孩|女孩|少女|少年|老师|同学|主人公|他们|她们|未知|不明|路人|制作人|[男女]角色|无人|[男女]子|[男女]人|[男女]性角色|某人|one|two|three|four|.*[:：\\[\\]{}。！？].*)");
    }

    private ObjectNode record(int n,String kind,String claim,String verdict,String quote) {
        var item=json.createObjectNode().put("page",n).put("kind",kind).put("claim",claim)
                .put("verdict",verdict).put("quote",quote);
        return checks.computeIfAbsent(n+"/"+kind+"/"+norm(claim),k->item);
    }

    private void identify(int n,String raw) {
        String name=ComicFeatures.clean(raw);
        if(!named(name) || !norm(words.getOrDefault(n,"")).contains(norm(name))) return;
        String base=name.replaceFirst("(?:同学|同學|さん|ちゃん|先生|小姐)$","");
        if(base.length()<2) base=name;
        var id=new Identity(boundaries.floor(n),base);
        cast.computeIfAbsent(id,k->new TreeSet<>()).add(n);
        record(n,"character",base,"supported",name);
    }

    private void propose(int n,String kind,String text,List<ObjectNode> pending) {
        String value=ComicFeatures.clean(text);
        if(value.isBlank() || ComicPurity.supplemental(value) || ComicPurity.placeholder(value)) {
            suppressed++;
            return;
        }
        var item=record(n,kind,value,"uncertain","");
        if(value.length()<=300 && !pages.getOrDefault(n,"").isBlank() && !pending.contains(item)) pending.add(item);
    }

    private void verify(List<ObjectNode> pending) {
        for(int i=0;i<pending.size();i+=8) {
            pulse.run();
            var batch=pending.subList(i,Math.min(i+8,pending.size()));
            List<Claim> input=new ArrayList<>();
            for(var item:batch) {
                int n=item.path("page").asInt();
                input.add(new Claim(input.size()+1,n,item.path("kind").asText(),item.path("claim").asText(),
                        limit(pages.get(n),900)));
            }
            JsonNode answer;
            try { answer=ai.checkClaims(input); }
            catch(RestClientException failed) { unavailable+=input.size(); continue; }
            if(answer==null || !"claims-1".equals(answer.path("version").asText())
                    || !model.equals(answer.path("modelVersion").asText()) || !answer.path("checks").isArray()
                    || answer.path("checks").size()!=batch.size()) { unavailable+=input.size(); continue; }
            for(int j=0;j<batch.size();j++) {
                var row=answer.path("checks").get(j);
                var request=input.get(j);
                String quote=row.path("quote").asText(""), verdict=row.path("verdict").asText("");
                if(row.path("id").asInt()!=j+1 || row.path("page").asInt()!=request.page
                        || !Set.of("supported","contradicted").contains(verdict) || norm(quote).length()<2
                        || !norm(request.evidence).contains(norm(quote)) || ComicPurity.supplemental(quote)) continue;
                batch.get(j).put("verdict",verdict).put("quote",quote);
            }
        }
    }

    private boolean supported(int n,String kind,String text) {
        var item=checks.get(n+"/"+kind+"/"+norm(text));
        return item!=null && "supported".equals(item.path("verdict").asText());
    }

    private static String relation(JsonNode link) {
        return link.path("source").asText()+"与"+link.path("target").asText()+"："+link.path("relation").asText();
    }

    Part chapter(ObjectNode chapter,List<Part> batch) {
        var nums=batch.stream().map(p->p.pages().get(0)).toList();
        for(var start:chapter.path("storyStarts")) boundaries.add(start.path("page").asInt());
        var pending=new ArrayList<ObjectNode>();
        for(int n:nums) {
            var names=INTRO.matcher(words.get(n));
            while(names.find()) identify(n,names.group(1));
            for(var name:chapter.path("characters")) identify(n,name.asText());
        }
        for(var event:chapter.path("events")) propose(event.path("page").asInt(),"event",event.path("action").asText(),pending);
        for(var facet:chapter.path("facets")) {
            int n=facet.path("page").asInt();
            String value=facet.path("value").asText();
            if("character".equals(facet.path("kind").asText())) identify(n,value);
            if("setting".equals(facet.path("kind").asText())) propose(n,"location",value,pending);
        }
        for(var link:chapter.path("links")) {
            int n=link.path("page").asInt();
            identify(n,link.path("source").asText());
            identify(n,link.path("target").asText());
            if(hasName(n,link.path("source").asText()) && hasName(n,link.path("target").asText()))
                propose(n,"relationship",relation(link),pending);
            else suppressed++;
        }
        verify(pending);
        var events=chapter.withArray("events");
        for(int i=events.size()-1;i>=0;i--) {
            var e=events.get(i);
            if(!supported(e.path("page").asInt(),"event",e.path("action").asText())) events.remove(i);
        }
        var links=chapter.withArray("links");
        for(int i=links.size()-1;i>=0;i--) {
            var l=links.get(i);
            int n=l.path("page").asInt();
            if(!supported(n,"relationship",relation(l)) || !hasName(n,l.path("source").asText())
                    || !hasName(n,l.path("target").asText())) links.remove(i);
        }
        var facets=chapter.withArray("facets");
        for(int i=facets.size()-1;i>=0;i--) {
            var f=facets.get(i);
            String kind=f.path("kind").asText(),v=f.path("value").asText();
            int page=f.path("page").asInt();
            if(ComicPurity.supplemental(v) || ComicPurity.placeholder(v) || "character".equals(kind)
                    || "setting".equals(kind) && !supported(page,"location",v)) facets.remove(i);
        }
        var local=chapter.putArray("factChecks");
        var names=chapter.putArray("characters");
        chapter.putArray("relationships");
        var lines=new StringJoiner("\n");
        for(int n:nums) {
            var hits=new LinkedHashSet<String>();
            for(var entry:cast.entrySet()) {
                var id=entry.getKey();
                if(id.start!=boundaries.floor(n) || !norm(words.get(n)).contains(norm(id.name))) continue;
                entry.getValue().add(n);
                hits.add(id.name);
                facets.addObject().put("page",n).put("kind","character").put("value",id.name);
                record(n,"character",id.name,"supported",id.name);
            }
            for(var check:checks.values()) if(check.path("page").asInt()==n) local.add(check);
            for(var start:chapter.path("storyStarts")) if(start.path("page").asInt()==n)
                lines.add("第"+n+"页 独立标题 "+start.path("cue").asText());
            if(!hits.isEmpty()) lines.add("第"+n+"页 提及 "+String.join("、",hits));
            boolean found=false;
            for(var e:events) if(e.path("page").asInt()==n) {
                found=true;
                timeline.add(((ObjectNode)e).deepCopy().put("storyStartPage",boundaries.floor(n)));
                lines.add("第"+n+"页 事件 "+e.path("action").asText());
            }
            if(!found && !pages.get(n).isBlank()) lines.add("第"+n+"页 待核材料 "+limit(pages.get(n),145));
        }
        cast.forEach((id,refs)->{ if(!Collections.disjoint(nums,refs)) names.add(id.name); });
        String text=lines.toString();
        if(text.isBlank()) text="未取得可定位的事件，请勿补写。";
        return new Part(nums,limit(text,1400));
    }

    private boolean hasName(int page,String value) {
        return cast.keySet().stream().anyMatch(id->id.start==boundaries.floor(page) &&
                (value.equals(id.name) || value.matches(Pattern.quote(id.name)+"(?:同学|同學|先生|小姐|さん|ちゃん)")));
    }

    // Rank candidate pages by shared bigrams. A match only routes the assertion for independent verification.
    private int candidate(String text) {
        String value=norm(text);
        var grams=new HashSet<String>();
        for(int i=1;i<value.length();i++) grams.add(value.substring(i-1,i+1));
        int best=0,score=0;
        for(var entry:pages.entrySet()) {
            String s=norm(entry.getValue());
            int weight=0;
            for(var gram:grams) if(s.contains(gram)) weight++;
            if(weight>score) { best=entry.getKey();score=weight; }
        }
        return best;
    }

    void finish(ObjectNode story) {
        var pending=new ArrayList<ObjectNode>();
        for(String key:List.of("summary","detailedSummary","plot","background","mainConflict")) {
            String value=ComicPurity.narrativeText(story.path(key).asText(""));
            story.put(key,value);
            for(String s:value.split("(?<=[。！？!?\\n])")) {
                if(s.isBlank()) continue;
                int n=candidate(s);
                if(ComicPurity.placeholder(s)) record(n,"statement",s,"uncertain","");
                else propose(n,"statement",s,pending);
            }
        }
        for(var location:story.path("locations")) {
            String value=location.asText();
            int n=candidate(value);
            if(!supported(n,"location",value)) propose(n,"location",value,pending);
        }
        verify(pending);
        var names=story.putArray("identities");
        var unique=new LinkedHashSet<String>();
        cast.forEach((id,refs)->{
            var person=names.addObject().put("name",id.name).put("storyStartPage",id.start);
            person.set("evidencePages",json.valueToTree(refs));
            unique.add(id.name);
        });
        story.set("characters",json.valueToTree(unique));
        story.set("timeline",json.valueToTree(timeline));
        story.set("factChecks",json.valueToTree(checks.values()));
        var refs=new TreeSet<Integer>();
        var places=new LinkedHashSet<String>();
        var links=new LinkedHashSet<String>();
        for(var r:checks.values()) if("supported".equals(r.path("verdict").asText())) {
            int n=r.path("page").asInt();
            String kind=r.path("kind").asText(),value=r.path("claim").asText();
            if("location".equals(kind)) places.add(value);
            if("relationship".equals(kind)) links.add(value);
            refs.add(n);
        }
        story.set("locations",json.valueToTree(places));
        story.set("relationships",json.valueToTree(links));
        var cited=story.putArray("evidencePages");
        var all=new ArrayList<>(refs);
        for(int i:ComicAnalysis.sample(all.size(),12)) cited.add(all.get(i-1));
        if(cited.isEmpty()) {
            // No authoritative citations: keep this draft out of the acceptance flow.
            throw new IllegalArgumentException("未获得可核实的原页引用");
        }
        if(boundaries.size()==1 && "collection".equals(story.path("storyForm").asText())) story.put("storyForm","uncertain");
        story.put("narrativeVersion","v4.4");
    }

    void report(ObjectNode quality) {
        int supported=0,contradicted=0;
        for(var row:checks.values()) switch(row.path("verdict").asText()) {
            case "supported" -> supported++;
            case "contradicted" -> contradicted++;
        }
        int unknown=checks.size()-supported-contradicted;
        quality.putObject("claims").put("supported",supported).put("contradicted",contradicted)
                .put("uncertain",unknown).put("unavailable",unavailable).put("suppressed",suppressed);
        var warnings=quality.withArray("warnings");
        if(unavailable>0) warnings.add("部分逐条核验不可用，已标记存疑");
        if(contradicted>0 || unknown>0 || suppressed>0 || supported==0)
            warnings.add("存在未证实、冲突或被隔离的断言，请核对事实与原页摘录");
        if(!warnings.isEmpty()) quality.put("requiresReview",true);
    }
}
