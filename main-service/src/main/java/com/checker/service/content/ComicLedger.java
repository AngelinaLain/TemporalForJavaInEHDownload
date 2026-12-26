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
    private ComicClues clues;
    private boolean roles,layers;
    private ComicJoint joint;
    void enableJoint(ComicNarrative.Stats stats) {
        enableLayers();
        joint=new ComicJoint(pages,boundaries,stats,ai,model,pulse);
    }

    void registerBoundaries(Collection<JsonNode> chapters) {
        for(var chapter:chapters) for(var row:chapter.path("storyStarts")) {
            int page=row.path("page").asInt();
            if(pages.containsKey(page)) boundaries.add(page);
        }
    }

    private Map<String,String> knownNames(int page) {
        var names=new LinkedHashMap<String,String>();
        aliases.forEach((id,base)->{
            if(names.size()<10 && id.start==boundaries.floor(page) && id.name.length()>=2 &&
                    base.length()>=2 && id.name.length()<=28 && base.length()<=28) names.put(id.name,base);
        });
        return names;
    }
    void enableLayers() { roles=true; layers=true; }
    private final Map<Identity,String> aliases=new LinkedHashMap<>();

    void enableRoles() { roles=true; }

    private String canonical(int page,String name) {
        if(!roles) return name;
        var key=new Identity(boundaries.floor(page),name);
        String known=aliases.get(key);
        if(known!=null) return known;
        String base=ComicClues.baseName(name);
        if(!base.equals(name) && ComicClues.person(base)) aliases.put(key,base);
        return base;
    }
    private final List<ObjectNode> relationships=new ArrayList<>();
    private final Map<Integer,String> sceneActions=new HashMap<>();

    void enableTracking(Map<Integer,String> ocr,Map<Integer,JsonNode> visual) {
        for(int n:pages.keySet()) {
            var clean=new StringJoiner("\n");
            for(String line:ocr.getOrDefault(n,words.get(n)).split("\\R"))
                if(!line.startsWith("存疑：") && !line.startsWith("框外参考：") && !ComicPurity.supplemental(line))
                    clean.add(line);
            words.put(n,clean.toString());
            for(String line:pages.get(n).split("\\R")) {
                if(line.startsWith("动作：")) sceneActions.putIfAbsent(n,line.substring(3));
                if(line.startsWith("画面：") || line.startsWith("动作：")) clean.add(line);
            }
            pages.put(n,clean.toString().strip());
        }
        clues=new ComicClues(words,visual);
    }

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
        if(clues!=null && (!ComicClues.person(name) || words.get(n).lines().noneMatch(line->
                norm(line.replaceFirst("^(?:对白|旁白|人工修订)[:：]","")).contains(norm(name))))) return;
        String base=name.replaceFirst("(?:同学|同學|さん|ちゃん|先生|小姐)$","");
        if(clues!=null) base=base.replaceFirst("(?:君|老师|大人|くん)$","");
        if(base.length()<2) base=name;
        base=canonical(n,base);
        if(roles && (!named(base) || !ComicClues.person(base))) return;
        if(roles && !name.equals(base)) aliases.putIfAbsent(new Identity(boundaries.floor(n),name),base);
        var id=new Identity(boundaries.floor(n),base);
        cast.computeIfAbsent(id,k->new TreeSet<>()).add(n);
        record(n,"character",base,"supported",name);
    }

    private void propose(int n,String kind,String text,List<ObjectNode> pending) {
        String value=ComicFeatures.clean(text);
        if(value.isBlank() || ComicPurity.supplemental(value) || ComicPurity.placeholder(value)
                || clues!=null && "location".equals(kind) && !ComicClues.location(value)
                || layers && "location".equals(kind) && (!ComicAssessment.place(value) ||
                     !words.getOrDefault(n,"").contains(value))) {
            suppressed++;
            return;
        }
        var item=record(n,kind,value,"uncertain","");
        if(joint!=null && !pages.containsKey(n)) item.put("reason","未提供对应页材料");
        if(value.length()<=300 && !pages.getOrDefault(n,"").isBlank() && !pending.contains(item)) pending.add(item);
    }

    private String evidenceFor(int n,String claim) {
        String text=pages.get(n);
        if(clues==null || text.length()<=900) return limit(text,900);
        // Reserve space for later dialogue and visible actions even on dense OCR pages.
        var focus=new StringJoiner("\n");
        var rest=new StringJoiner("\n");
        for(String line:text.split("\\R")) {
            if(line.contains(claim) || line.startsWith("动作：") || line.startsWith("画面：")
                    || ComicRevision.similarity(line,claim)>0.20) focus.add(limit(line,260));
            else rest.add(limit(line,200));
        }
        return limit(focus+"\n"+rest,900).strip();
    }

    private void verify(List<ObjectNode> pending) {
        if(joint!=null) {
            joint.verify(pending,this::knownNames);
            unavailable=joint.failed;
            return;
        }
        for(int i=0;i<pending.size();i+=8) {
            pulse.run();
            var batch=pending.subList(i,Math.min(i+8,pending.size()));
            List<Claim> input=new ArrayList<>();
            for(var item:batch) {
                int n=item.path("page").asInt();
                input.add(new Claim(input.size()+1,n,item.path("kind").asText(),item.path("claim").asText(),
                        evidenceFor(n,item.path("claim").asText())));
            }
            JsonNode answer;
            try { answer=layers?ai.checkLayers(input):roles?ai.checkRoles(input):ai.checkClaims(input); }
            catch(RestClientException failed) { unavailable+=input.size(); continue; }
            if(answer==null || !(layers?"roles-3":roles?"roles-2":"claims-1").equals(answer.path("version").asText())
                    || !model.equals(answer.path("modelVersion").asText()) || !answer.path("checks").isArray()
                    || answer.path("checks").size()!=batch.size()) { unavailable+=input.size(); continue; }
            for(int j=0;j<batch.size();j++) {
                var row=answer.path("checks").get(j);
                var request=input.get(j);
                String quote=row.path("quote").asText(""), verdict=row.path("verdict").asText("");
                if(row.path("id").asInt()!=j+1 || row.path("page").asInt()!=request.page) continue;
                if(roles) {
                    for(String key:List.of("roles","reason","source","weight","reversed","invalidReason","originalVerdict"))
                        if(row.has(key)) batch.get(j).set(key,row.get(key));
                    if("uncertain".equals(verdict) && !quote.isBlank() && norm(request.evidence).contains(norm(quote)))
                        batch.get(j).put("quote",quote);
                }
                if(!Set.of("supported","contradicted").contains(verdict) || norm(quote).length()<2
                        || !norm(request.evidence).contains(norm(quote)) || ComicPurity.supplemental(quote)) continue;
                if(clues!=null && "location".equals(request.kind) && !norm(quote).contains(norm(request.claim))) continue;
                if(layers && "supported".equals(verdict) && futureMismatch(request.claim,quote)) {
                    batch.get(j).put("verdict","uncertain").put("quote",quote)
                            .put("invalidReason","tense").put("reason","计划或未来状态不能证明事情已经发生");
                    continue;
                }
                batch.get(j).put("verdict",verdict).put("quote",quote);
            }
        }
    }

    static boolean futureMismatch(String claim,String quote) {
        String future=".*(?:将会|即将|你会|将要|打算|准备要|希望|计划|将成为|会成为|以后|明天).*";
        return quote.matches(future) && !claim.matches(future)
                && claim.matches(".*(?:已|成为了|变成了|完成了|最终|后来|结果|成功|如今是|现在是).*");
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
        if(roles) for(int n:nums) for(var m:clues.at(n)) {
            if("alias".equals(m.kind()) && !m.alias().equals(m.value()))
                aliases.putIfAbsent(new Identity(boundaries.floor(n),m.alias()),ComicClues.baseName(m.value()));
        }
        for(int n:nums) {
            var names=INTRO.matcher(words.get(n));
            while(names.find()) identify(n,names.group(1));
            for(var name:chapter.path("characters")) identify(n,name.asText());
        }
        if(clues!=null) {
            chapter.put("summary",ComicClues.anonymous(chapter.path("summary").asText()));
            var actions=chapter.withArray("events");
            var covered=new HashSet<Integer>();
            for(var event:actions) {
                String raw=event.path("action").asText();
                if(ComicPurity.placeholder(raw)) ((ObjectNode)event).put("action",ComicClues.anonymous(raw)).put("anonymous",true);
                covered.add(event.path("page").asInt());
            }
            for(int n:nums) {
                if(!covered.contains(n) && sceneActions.containsKey(n))
                    actions.addObject().put("page",n).put("action",ComicClues.anonymous(sceneActions.get(n))).put("fromScene",true);
                for(var m:clues.at(n)) switch(m.kind()) {
                    case "character" -> identify(n,m.value());
                    case "alias" -> {
                        identify(n,m.value());
                        identify(n,m.alias());
                    }
                    case "location" -> propose(n,"location",m.value(),pending);
                    case "term" -> chapter.withArray("facets").addObject().put("page",n).put("kind","keyword").put("value",m.value());
                }
            }
        }
        if(joint!=null) {
            var atoms=chapter.arrayNode();
            for(var event:chapter.path("events")) {
                for(String part:ComicJoint.split(event.path("action").asText())) {
                    ObjectNode copy=event.deepCopy();
                    copy.put("action",part);
                    atoms.add(copy);
                }
            }
            chapter.set("events",atoms);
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
        if(clues!=null) {
            var retry=new ArrayList<ObjectNode>();
            for(int n:nums) {
                if(!sceneActions.containsKey(n)) continue;
                boolean covered=false;
                for(var e:events) if(e.path("page").asInt()==n) covered=true;
                String action=ComicClues.anonymous(sceneActions.get(n));
                if(!covered && !checks.containsKey(n+"/event/"+norm(action))) propose(n,"event",action,retry);
            }
            verify(retry);
            for(var e:retry) if("supported".equals(e.path("verdict").asText()))
                events.addObject().put("page",e.path("page").asInt()).put("action",e.path("claim").asText()).put("fromScene",true);
        }
        var links=chapter.withArray("links");
        for(int i=links.size()-1;i>=0;i--) {
            var l=links.get(i);
            int n=l.path("page").asInt();
            if(!supported(n,"relationship",relation(l)) || !hasName(n,l.path("source").asText())
                    || !hasName(n,l.path("target").asText())) links.remove(i);
        }
        if(clues!=null) {
            for(var link:links) relationships.add(((ObjectNode)link).deepCopy());
            var verified=new LinkedHashSet<String>();
            for(var event:events) {
                String action=event.path("action").asText();
                var check=checks.get(event.path("page").asInt()+"/event/"+norm(action));
                if(roles && check!=null && check.path("weight").asDouble(1)<1) {
                    ((ObjectNode)event).put("visualOnly",true);
                    continue;
                }
                verified.add(action.replaceAll("[。！？]+$",""));
            }
            if(!verified.isEmpty()) chapter.put("summary",String.join("。",verified)+"。");
            else chapter.put("summary","本段暂无核实事件，请查看原页证据。");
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
                if(id.start!=boundaries.floor(n) || (!entry.getValue().contains(n) && !norm(words.get(n)).contains(norm(id.name)))) continue;
                entry.getValue().add(n);
                hits.add(id.name);
                facets.addObject().put("page",n).put("kind","character").put("value",id.name);
                record(n,"character",id.name,"supported",id.name);
            }
            for(var check:checks.values()) if(check.path("page").asInt()==n) local.add(check);
            for(var start:chapter.path("storyStarts")) if(start.path("page").asInt()==n)
                lines.add("第"+n+"页 独立标题 "+start.path("cue").asText());
            if(!hits.isEmpty()) lines.add("第"+n+"页 提及 "+String.join("、",hits));
            if(clues!=null) for(var m:clues.at(n)) {
                if("organization".equals(m.kind())) lines.add("第"+n+"页 提及组织 "+m.value());
                if("term".equals(m.kind())) lines.add("第"+n+"页 原文术语 "+m.value());
                if("location".equals(m.kind()) && supported(n,"location",m.value()))
                    lines.add("第"+n+"页 提及地点 "+m.value());
            }
            boolean found=false;
            for(var e:events) if(e.path("page").asInt()==n) {
                found=true;
                timeline.add(((ObjectNode)e).deepCopy().put("storyStartPage",boundaries.floor(n)));
                var fact=checks.get(n+"/event/"+norm(e.path("action").asText()));
                boolean visual=roles && fact!=null && fact.path("weight").asDouble(1)<1;
                if(visual) timeline.get(timeline.size()-1).put("visualOnly",true);
                lines.add("第"+n+"页 "+(visual?"画面动作，仅作参考 ":"事件 ")+e.path("action").asText());
            }
            if(layers && !words.get(n).isBlank()) lines.add("第"+n+"页 原文 "+limit(words.get(n),165));
            else if(roles && found && !words.get(n).isBlank()) lines.add("第"+n+"页 原文 "+limit(words.get(n),120));
            if(!layers && !found && (clues==null || !words.get(n).isBlank()) && !pages.get(n).isBlank()) lines.add("第"+n+"页 待核材料 "+limit(clues==null?pages.get(n):words.get(n),145));
        }
        cast.forEach((id,refs)->{ if(!Collections.disjoint(nums,refs)) names.add(id.name); });
        String text=lines.toString();
        if(text.isBlank()) text="未取得可定位的事件，请勿补写。";
        return new Part(nums,limit(text,1400));
    }

    private boolean hasName(int page,String value) {
        String resolved=canonical(page,value);
        return cast.keySet().stream().anyMatch(id->id.start==boundaries.floor(page) &&
                (resolved.equals(id.name) || value.matches(Pattern.quote(id.name)+"(?:同学|同學|先生|小姐|さん|ちゃん)")));
    }

    // Rank candidate pages by shared bigrams. A match only routes the assertion for independent verification.
    private int candidate(String text) {
        if(joint!=null) {
            var refs=ComicJoint.explicit(text);
            if(!refs.isEmpty()) return refs.get(0);
        }
        String value=norm(text);
        var grams=new HashSet<String>();
        for(int i=1;i<value.length();i++) grams.add(value.substring(i-1,i+1));
        int best=0,score=0;
        for(var entry:pages.entrySet()) {
            String s=norm(entry.getValue());
            int weight=0;
            String primary=roles?norm(words.get(entry.getKey())):"";
            for(var gram:grams) if(s.contains(gram)) weight+=roles && primary.contains(gram)?3:1;
            if(weight>score) { best=entry.getKey();score=weight; }
        }
        return best;
    }

    private record Compound(ObjectNode parent,List<ObjectNode> children) {}

    void finish(ObjectNode story) {
        var compounds=new ArrayList<Compound>();
        var pending=new ArrayList<ObjectNode>();
        for(String key:List.of("summary","detailedSummary","plot","background","mainConflict")) {
            String value=ComicPurity.narrativeText(story.path(key).asText(""));
            if(clues!=null) value=ComicClues.anonymous(value);
            story.put(key,value);
            for(String s:value.split("(?<=[。！？!?\\n])")) {
                if(s.isBlank()) continue;
                int n=candidate(s);
                if(joint!=null && ComicJoint.split(s).size()>1) {
                    var children=new ArrayList<ObjectNode>();
                    for(String part:ComicJoint.split(s)) {
                        int anchor=candidate(part);
                        var child=record(anchor,"statement",ComicFeatures.clean(part),"uncertain","");
                        children.add(child);
                        propose(anchor,"statement",part,pending);
                    }
                    compounds.add(new Compound(record(n,"statement",s,"uncertain",""),children));
                    continue;
                }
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
        for(var pair:compounds) ComicJoint.aggregate(pair.parent,pair.children);
        if(clues!=null) {
            clues.append(story,boundaries);
            var previous=new HashMap<List<String>,ObjectNode>();
            relationships.sort(Comparator.comparingInt(r->r.path("page").asInt()));
            for(var r:relationships) {
                int n=r.path("page").asInt();
                String a=r.path("source").asText(), b=r.path("target").asText();
                var old=previous.put(List.of(boundaries.floor(n).toString(),a,b),r);
                if(old!=null && old.path("page").asInt()<n && !old.path("relation").equals(r.path("relation")))
                    story.withArray("changes").addObject().put("kind","relationship").put("subject",a+"与"+b)
                            .put("fromPage",old.path("page").asInt()).put("page",n)
                            .put("before",old.path("relation").asText()).put("after",r.path("relation").asText());
            }
            ComicRevision.repair(story,checks.values(),timeline);
            if(joint!=null) ComicRevision.rebuild(story,checks.values());
        }
        var names=story.putArray("identities");
        var unique=new LinkedHashSet<String>();
        cast.forEach((id,refs)->{
            var person=names.addObject().put("name",id.name).put("storyStartPage",id.start);
            if(roles) {
                var namesUsed=person.putArray("aliases");
                aliases.forEach((key,canonical)->{
                    if(key.start==id.start && canonical.equals(id.name) && !key.name.equals(id.name)) namesUsed.add(key.name);
                });
            }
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
            if(joint!=null) for(var ref:r.path("citations")) refs.add(ref.path("page").asInt());
        }
        story.set("locations",json.valueToTree(places));
        story.set("relationships",json.valueToTree(links));
        var cited=story.putArray("evidencePages");
        var all=new ArrayList<>(refs);
        for(int i:ComicAnalysis.sample(all.size(),12)) cited.add(all.get(i-1));
        if(cited.isEmpty() && clues!=null) {
            for(var r:checks.values()) {
                int n=r.path("page").asInt();
                if(n>0 && pages.containsKey(n) && !pages.get(n).isBlank()) refs.add(n);
            }
            var review=new ArrayList<>(refs);
            for(int i:ComicAnalysis.sample(review.size(),12)) cited.add(review.get(i-1));
            story.put("fallback",true).put("fallbackReason","没有已核实事实，页码只供人工检查");
        }
        if(cited.isEmpty()) {
            // No authoritative citations: keep this draft out of the acceptance flow.
            throw new IllegalArgumentException("未获得可核实的原页引用");
        }
        if(boundaries.size()==1 && "collection".equals(story.path("storyForm").asText())) story.put("storyForm","uncertain");
        story.put("narrativeVersion",clues==null?"v4.4":"v4.5");
    }

    int anchors(ObjectNode story) { return ComicRevision.anchors(story,pages.values()); }

    void report(ObjectNode quality) {
        int supported=0,contradicted=0;
        for(var row:checks.values()) if(!row.has("parts")) switch(row.path("verdict").asText()) {
            case "supported" -> supported++;
            case "contradicted" -> contradicted++;
        }
        int unknown=(int)checks.values().stream().filter(x->!x.has("parts")).count()-supported-contradicted;
        quality.putObject("claims").put("supported",supported).put("contradicted",contradicted)
                .put("uncertain",unknown).put("unavailable",unavailable).put("suppressed",suppressed);
        var warnings=quality.withArray("warnings");
        if(unavailable>0) warnings.add("部分逐条核验不可用，已标记存疑");
        if(contradicted>0 || unknown>0 || suppressed>0 || supported==0)
            warnings.add("存在未证实、冲突或被隔离的断言，请核对事实与原页摘录");
        if(!warnings.isEmpty()) quality.put("requiresReview",true);
    }
}
