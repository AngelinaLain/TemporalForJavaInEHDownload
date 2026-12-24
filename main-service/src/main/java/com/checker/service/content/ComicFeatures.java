package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.text.Normalizer;
import java.util.*;

import static com.checker.service.content.ComicAnalysis.limit;

/** Derive independent search inputs directly from the numbered windows, before book-level compression. */
final class ComicFeatures {
    static final Set<String> KINDS=Set.of("theme","genre","setting","emotion","trope","keyword",
            "character","pace","perspective","visualStyle","turningPoint");
    private record Signal(String kind,String value,String source,String target,int start) {}
    private final NavigableSet<Integer> starts=new TreeSet<>(Set.of(0));
    private final Map<Signal,SortedSet<Integer>> signals=new LinkedHashMap<>();
    private final Map<String,String> texts=new LinkedHashMap<>();
    private final ObjectMapper json;
    private final ObjectNode document;

    ComicFeatures(ObjectMapper json,JsonNode story) {
        this.json=json;
        document=json.createObjectNode();
        for(String field:List.of("storyForm","incompleteFields","summary","detailedSummary","plot","contentType","language","background",
                "mainConflict","endingType","evidencePages","characters","relationships","locations",
                "uncertain","themes"))
            if(story.hasNonNull(field)) document.set(field,story.get(field));
        document.putArray("chapters");
        put("plot",join(story,"detailedSummary","plot","background","mainConflict"));
    }

    static String clean(String value) {
        return Normalizer.normalize(value,Normalizer.Form.NFKC).strip().replaceAll("(?U)\\s+"," ");
    }

    private static String join(JsonNode item,String... fields) {
        var words=new LinkedHashSet<String>();
        for(String field:fields) {
            String value=clean(item.path(field).asText(""));
            if(!value.isBlank()) words.add(value);
        }
        return String.join("\n",words);
    }

    private void put(String key,String text) {
        if(text.isBlank()) return;
        int offset=0,chunk=1;
        while(offset<text.length()) {
            String part=limit(text.substring(offset),4096);
            texts.put(chunk==1?key:key+"-"+chunk,part);
            offset+=part.length();
            chunk++;
        }
    }

    private void add(Signal signal,int page) {
        if(ComicPurity.promotional(signal.value) || ComicPurity.promotional(signal.source)
                || ComicPurity.promotional(signal.target)) return;
        signals.computeIfAbsent(signal,k->new TreeSet<>()).add(page);
    }

    void chapter(int number,List<Integer> pages,JsonNode chapter) {
        ComicProfiles.validateWindow(chapter,new HashSet<>(pages));
        var c=document.withArray("chapters").addObject().put("number",number);
        c.set("pages",json.valueToTree(pages));
        for(var start:chapter.path("storyStarts")) starts.add(start.path("page").asInt());
        for(String key:List.of("fallback","fallbackReason","storyStarts","summary","events","evidencePages","uncertain","characters","relationships"))
            if(chapter.hasNonNull(key)) c.set(key,chapter.get(key));
        var input=new StringJoiner("\n").add(chapter.path("summary").asText());
        for(var event:chapter.path("events")) input.add(event.path("action").asText());
        put("chapter-"+number,input.toString());
        for(var f:chapter.path("facets")) {
            int page=f.path("page").asInt();
            String kind=f.path("kind").asText();
            add(new Signal(kind,clean(f.path("value").asText()),"","","character".equals(kind)?starts.floor(page):0),page);
        }
        for(var r:chapter.path("links"))
            add(new Signal("relationship",clean(r.path("relation").asText()),
                    clean(r.path("source").asText()),clean(r.path("target").asText()),starts.floor(r.path("page").asInt())),r.path("page").asInt());
    }

    ObjectNode finish(JsonNode tags,JsonNode visual) {
        var facets=document.putArray("facets");
        Map<String,Set<String>> groups=new TreeMap<>();
        signals.forEach((key,pages)->{
            var item=facets.addObject().put("kind",key.kind).put("value",key.value);
            item.set("evidencePages",json.valueToTree(pages));
            String value=key.value;
            if(!key.source.isEmpty()) {
                item.put("source",key.source).put("target",key.target);
                value=key.source+" 与 "+key.target+" "+value;
            }
            if(key.start>0) {
                item.put("storyStartPage",key.start);
                value="第"+key.start+"页起 · "+value;
            }
            groups.computeIfAbsent(key.kind,k->new LinkedHashSet<>()).add(value);
        });
        groups.forEach((kind,values)->put(kind,String.join("、",values)));
        if(tags.isArray()) {
            var names=new TreeSet<String>();
            for(var tag:tags) if(tag.isTextual() && !tag.asText().isBlank() && !ComicPurity.promotional(tag.asText())) names.add(clean(tag.asText()));
            document.set("tags",json.valueToTree(names));
            put("tags",String.join("、",names));
        }
        // Existing CLIP labels have a separate model and archive page numbering.
        if(visual!=null) document.set("visual",visual);
        document.set("featureTexts",json.valueToTree(texts));
        return document;
    }
}
