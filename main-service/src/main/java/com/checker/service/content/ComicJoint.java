package com.checker.service.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.web.client.RestClientException;

import static com.checker.service.content.ComicAnalysis.limit;

/** Evidence is bounded to one explicitly identified story. Never use the answer key to retrieve pages. */
final class ComicJoint {
    private static final Pattern PAGE=Pattern.compile("第\\s*(\\d{1,6}(?:\\s*[-–—~～至、,，和及]\\s*\\d{1,6})*)\\s*页");
    private static final Pattern SPLIT=Pattern.compile("[；;]|[,，](?=(?:随后|接着|然后|之后|后来|与此同时|最后|另一边|第\\s*\\d+\\s*页))");
    record Nearby(int page,String text) {}
    record Input(int id,int page,String kind,String claim,String evidence,List<Nearby> context,Map<String,String> aliases) {}
    private final Map<Integer,String> pages;
    private final NavigableSet<Integer> starts;
    private final ComicNarrative.Stats stats;
    private final ComicEvidence ai;
    private final String version;
    private final Runnable pulse;
    int failed;

    ComicJoint(Map<Integer,String> pages,NavigableSet<Integer> starts,ComicNarrative.Stats stats,
               ComicEvidence ai,String version,Runnable pulse) {
        this.pages=pages;
        this.starts=starts;
        this.stats=stats;
        this.ai=ai;
        this.version=version;
        this.pulse=pulse;
    }

    static boolean available(JsonNode caps) {
        return "v4.9".equals(caps.path("narrativeVersion").asText())
                && "roles-4".equals(caps.path("roleCheckVersion").asText())
                && "audit-3".equals(caps.path("auditVersion").asText());
    }

    static List<String> split(String sentence) {
        return Arrays.stream(SPLIT.split(sentence)).map(String::strip).filter(s->!s.isBlank()).distinct().toList();
    }

    static List<Integer> explicit(String text) {
        var out=new LinkedHashSet<Integer>();
        var matcher=PAGE.matcher(text);
        while(matcher.find()) {
            String body=matcher.group(1).replaceAll("\\s+","");
            var numbers=Pattern.compile("\\d+").matcher(body);
            int last=0;
            while(numbers.find()) {
                int next=Integer.parseInt(numbers.group());
                if(numbers.start()>0 && "-–—~～至".indexOf(body.charAt(numbers.start()-1))>=0) {
                    if(next<last || next-last>3) return List.of(0);
                    for(int n=last+1;n<next;n++) out.add(n);
                }
                out.add(next);
                last=next;
            }
        }
        return List.copyOf(out);
    }

    private static String key(String s) {
        return ComicFeatures.clean(s).replaceAll("(?U)\\s+","").toLowerCase(Locale.ROOT);
    }

    private String extract(int page,String claim,int max) {
        String clean=PAGE.matcher(claim).replaceAll("");
        var lines=pages.get(page).lines().filter(s->!s.isBlank()).distinct()
                .sorted(Comparator.comparingDouble((String s)->(s.startsWith("动作：") || s.startsWith("画面：")?0:1)
                        +ComicRevision.similarity(clean,s)).reversed()).toList();
        return limit(String.join("\n",lines),max).strip();
    }

    List<Integer> route(int n,String claim) {
        if(!pages.containsKey(n) || pages.get(n).isBlank()) return List.of();
        var group=starts.floor(n);
        var chosen=new LinkedHashSet<Integer>();
        chosen.add(n);
        for(int p:explicit(claim)) {
            if(!pages.containsKey(p) || pages.get(p).isBlank() || !Objects.equals(starts.floor(p),group))
                return List.of();
            chosen.add(p);
        }
        if(chosen.size()>4) return List.of();
        String clean=PAGE.matcher(claim).replaceAll("");
        var ranked=new ArrayList<Map.Entry<Integer,Double>>();
        for(var row:pages.entrySet()) {
            int p=row.getKey();
            if(!Objects.equals(starts.floor(p),group) || chosen.contains(p) || row.getValue().isBlank()) continue;
            double sim=row.getValue().lines().filter(s->!s.startsWith("动作：") && !s.startsWith("画面："))
                    .mapToDouble(s->ComicRevision.similarity(s,clean)).max().orElse(0);
            if(sim>=0.13 || Math.abs(p-n)==1)
                ranked.add(Map.entry(p,sim+(Math.abs(p-n)==1?0.12:0)));
        }
        ranked.sort(Map.Entry.<Integer,Double>comparingByValue().reversed());
        for(var r:ranked) if(chosen.size()<4) chosen.add(r.getKey());
        return List.copyOf(chosen);
    }

    private boolean local(ObjectNode item,int page,String claim) {
        if(!"production".equals(stats.assessmentMode) || key(claim).length()<5) return false;
        for(String line:pages.get(page).split("\\R")) {
            if(!line.startsWith("旁白：") && !line.startsWith("人工修订：")) continue;
            String text=line.substring(line.indexOf('：')+1).strip();
            if(text.length()>72 || !key(text).equals(key(claim)) || ComicPurity.supplemental(text)) continue;
            String label=line.substring(0,line.indexOf('：'));
            item.put("verdict","supported").put("weight",1).put("source",label).put("quote",text)
                    .put("reason","人工修订或旁白原句完全匹配").put("local",true);
            item.putArray("citations").addObject().put("page",page).put("quote",text).put("source",label).put("weight",1);
            stats.localChecks++;
            return true;
        }
        return false;
    }

    void verify(List<ObjectNode> items,java.util.function.IntFunction<Map<String,String>> names) {
        var batch=new ArrayList<Input>();
        var rows=new ArrayList<ObjectNode>();
        for(var item:items) {
            String value=item.path("claim").asText(),kind=item.path("kind").asText();
            int page=item.path("page").asInt();
            var candidates=route(page,value);
            if(candidates.isEmpty()) { item.put("reason","没有同篇完整证据页"); continue; }
            var routed=item.putArray("candidatePages");
            candidates.forEach(routed::add);
            if(("event".equals(kind)||"statement".equals(kind)) && local(item,page,value)) continue;
            var context=new ArrayList<Nearby>();
            int size=candidates.size();
            int budget=size==1?900:size==2?900:size==3?740:640;
            for(int p:candidates) if(p!=page) context.add(new Nearby(p,extract(p,value,(1600-budget)/(size-1))));
            batch.add(new Input(batch.size()+1,page,kind,value,extract(page,value,budget),context,names.apply(page)));
            rows.add(item);
            if(batch.size()==4) { submit(batch,rows); batch.clear(); rows.clear(); }
        }
        if(!batch.isEmpty()) submit(batch,rows);
    }

    private void submit(List<Input> batch,List<ObjectNode> rows) {
        pulse.run();
        JsonNode result;
        try { result=ai.joint(batch); }
        catch(RestClientException bad) { result=null; }
        if(result==null || !"roles-4".equals(result.path("version").asText())
                || !version.equals(result.path("modelVersion").asText()) || result.path("checks").size()!=batch.size()) {
            failed+=batch.size();
            rows.forEach(r->r.put("invalidReason","unavailable"));
            return;
        }
        stats.cacheHits+=result.path("cacheHits").asInt();
        stats.submitted+=result.path("submitted").asInt();
        for(int i=0;i<batch.size();i++) apply(rows.get(i),batch.get(i),result.path("checks").get(i));
    }

    static void apply(ObjectNode item,Input in,JsonNode row) {
        if(row==null || row.path("id").asInt()!=in.id || row.path("page").asInt()!=in.page) {
            item.put("invalidReason","mismatch");
            return;
        }
        for(String k:List.of("reason","invalidReason","originalVerdict","state","roles","cached"))
            if(row.has(k)) item.set(k,row.get(k));
        if(row.has("invalidReason")) return;
        var cited=new LinkedHashSet<Integer>();
        var sources=new HashMap<Integer,String>();
        sources.put(in.page,in.evidence);
        for(var c:in.context) sources.put(c.page,c.text);
        double weight=1;
        for(var ref:row.path("citations")) {
            int n=ref.path("page").asInt();
            String quote=ref.path("quote").asText("");
            if(!sources.containsKey(n) || key(quote).length()<2 || ComicPurity.supplemental(quote)
                    || sources.get(n).lines().noneMatch(s->key(s).contains(key(quote)))) {
                item.put("invalidReason","badCitation");
                return;
            }
            if(ComicLedger.futureMismatch(in.claim,quote) && "supported".equals(row.path("verdict").asText())) {
                item.put("reason","未来或条件不能证明事实已经发生");
                return;
            }
            weight=Math.min(weight,ref.path("weight").asDouble(0));
            cited.add(n);
        }
        if(cited.isEmpty()) return;
        item.set("citations",row.get("citations"));
        for(String k:List.of("quote","source","reversed")) if(row.has(k)) item.set(k,row.get(k));
        if(!cited.containsAll(explicit(in.claim)) || !in.kind.equals("statement") && !cited.contains(in.page)) {
            item.put("reason","缺少断言指定页的引文");
            return;
        }
        if(in.kind.equals("statement")) item.put("page",cited.iterator().next());
        String verdict=row.path("verdict").asText();
        if(Set.of("supported","contradicted").contains(verdict))
            item.put("weight",weight).put("verdict",verdict);
    }

    static void aggregate(ObjectNode parent,List<ObjectNode> children) {
        boolean conflict=false,ok=true;
        double weight=1;
        var refs=parent.putArray("citations");
        var parts=parent.putArray("parts");
        for(var part:children) {
            parts.add(part.path("claim").asText());
            conflict|="contradicted".equals(part.path("verdict").asText());
            ok&="supported".equals(part.path("verdict").asText());
            weight=Math.min(weight,part.path("weight").asDouble(0));
            part.path("citations").forEach(refs::add);
        }
        parent.put("verdict",conflict?"contradicted":ok?"supported":"uncertain")
                .put("reason","按拆分事实合并").put("weight",weight);
        if(!refs.isEmpty()) parent.put("quote",refs.get(0).path("quote").asText()).put("page",refs.get(0).path("page").asInt());
    }
}
