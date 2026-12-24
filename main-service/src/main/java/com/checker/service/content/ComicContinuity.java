package com.checker.service.content;

import com.checker.service.content.ComicEvidence.Part;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

import static com.checker.service.content.ComicFeatures.clean;

/** Keep page-backed signals outside the lossy hierarchy of summaries. */
final class ComicContinuity {
    private record Pair(int start,String source,String target) {}
    private final NavigableMap<Integer,String> starts=new TreeMap<>();
    private final Map<Pair,Map<String,SortedSet<Integer>>> links=new LinkedHashMap<>();

    void collect(JsonNode chapter) {
        for(var start:chapter.path("storyStarts"))
            starts.put(start.path("page").asInt(),clean(start.path("cue").asText()));
        for(var link:chapter.path("links")) {
            int page=link.path("page").asInt();
            var pair=new Pair(Objects.requireNonNullElse(starts.floorKey(page),0),
                    clean(link.path("source").asText()),clean(link.path("target").asText()));
            links.computeIfAbsent(pair,k->new LinkedHashMap<>())
                    .computeIfAbsent(clean(link.path("relation").asText()),k->new TreeSet<>()).add(page);
        }
    }

    Set<Integer> reviewPages() {
        var priority=new LinkedHashSet<Integer>();
        links.values().stream().filter(m->m.size()>1).forEach(m->m.values().forEach(p->priority.add(p.first())));
        priority.addAll(starts.keySet());
        links.values().forEach(m->m.values().forEach(p->priority.add(p.last())));
        return priority;
    }

    /** A compact evidence index for the final pass. Include only pages actually referenced in the index. */
    List<Part> withIndex(List<Part> parts) {
        if(starts.isEmpty() && links.isEmpty()) return parts;
        var lines=new ArrayList<Part>();
        starts.forEach((n,cue)->lines.add(new Part(List.of(n),"第"+n+"页分篇线索「"+cue+"」")));
        links.forEach((pair,relations)->{
            String scope=pair.start==0?"":"第"+pair.start+"页起的篇内";
            String names=scope+pair.source+"→"+pair.target;
            if(relations.size()>1) {
                lines.add(new Part(relations.values().stream().map(SortedSet::first).limit(4).toList(),
                    names+"关系说法不同，未核实，不可断言"));
            } else {
                var entry=relations.entrySet().iterator().next();
                var pages=entry.getValue();
                var refs=pages.size()==1?List.of(pages.first()):List.of(pages.first(),pages.last());
                lines.add(new Part(refs,names+"："+entry.getKey()));
            }
        });
        var index=new StringBuilder("分篇与关系核对表，仅供校对，线索不足勿强行分篇。");
        Set<Integer> pages=new TreeSet<>();
        for(int i:ComicAnalysis.sample(lines.size(),12)) {
            var line=lines.get(i-1);
            if(index.length()+line.text().length()+line.pages().toString().length()>850) break;
            index.append("\n").append(line.pages()).append(" ").append(line.text());
            pages.addAll(line.pages());
        }
        if(pages.isEmpty()) return parts;
        var result=new ArrayList<>(parts);
        result.add(new Part(List.copyOf(pages),index.toString()));
        return result;
    }

    void review(ObjectNode quality,JsonNode story) {
        var warnings=quality.withArray("warnings");
        var checks=quality.putArray("relationshipChecks");
        links.forEach((pair,relations)->{
            if(relations.size()<2) return;
            var item=checks.addObject().put("source",pair.source).put("target",pair.target);
            var values=item.putArray("claims");
            relations.forEach((name,pages)->{
                var refs=values.addObject().put("relation",name).putArray("pages");
                refs.add(pages.first());
                if(pages.size()>1) refs.add(pages.last());
            });
        });
        if(!checks.isEmpty()) warnings.add("同一篇内出现不同的关系描述，请核对人物身份或关系变化");
        if(starts.size()>1 && !"collection".equals(story.path("storyForm").asText()))
            warnings.add("多处分篇线索与整本分类不一致，请核对是否合并了独立故事");
        if(!story.path("incompleteFields").isEmpty())
            warnings.add("模型输出存在未完整收尾的文本，请核对简介和剧情");
        if(!warnings.isEmpty()) quality.put("requiresReview",true);
    }
}
