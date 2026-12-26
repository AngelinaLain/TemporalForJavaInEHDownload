package com.checker.service.content;

import com.fasterxml.jackson.databind.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@Service
public class ComicEvidence {
    static final String BASE="http://eh-ai-service/api/ai/embedding/content";
    private final RestTemplate http;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public ComicEvidence(@Qualifier("comicHttp") RestTemplate http,JdbcTemplate db,ObjectMapper json) {
        this.http=http;
        this.db=db;
        this.json=json;
    }

    public JsonNode capabilities() { return http.getForObject(BASE,JsonNode.class); }

    JsonNode page(long gid, int number, String kind, byte[] image, String lang, String direction,
                  String version, String context, Integer promptVersion, String prompt) throws Exception {
        return page(gid,number,kind,image,lang,direction,version,context,promptVersion,prompt,()->{});
    }

    JsonNode page(long gid,int number,String kind,byte[] image,String lang,String direction,
                  String version,String context,Integer promptVersion,String prompt,Runnable pulse) throws Exception {
        var digest=MessageDigest.getInstance("SHA-256");
        digest.update(image);
        String cacheKey="jpeg2200-v1|"+lang+"|"+direction+"|"+version+"|"+context;
        // OCR 与提示词无关，继续沿用旧缓存；画面/分镜证据必须随提示词版本隔离。
        if (!"ocr".equals(kind) && promptVersion!=null && prompt!=null)
            cacheKey+="|prompt-v"+promptVersion+"|task:"+prompt;
        String key=HexFormat.of().formatHex(digest.digest(cacheKey.getBytes(StandardCharsets.UTF_8)));
        var cached=db.queryForList("SELECT evidence FROM eh_comic_page_cache WHERE gid=? AND page_no=? AND kind=? AND cache_key=?",
                String.class,gid,number,kind,key);
        if (!cached.isEmpty()) return json.readTree(cached.get(0));
        var parts=new LinkedMultiValueMap<String,Object>();
        parts.add("image",new ByteArrayResource(image) {
            @Override public String getFilename(){return "page.jpg";}
        });
        parts.add("kind",kind);
        parts.add("pageNumber",String.valueOf(number));
        parts.add("language",lang);
        parts.add("direction",direction);
        parts.add("context",context);
        if (!"ocr".equals(kind) && prompt!=null && !prompt.isBlank()) parts.add("prompt",prompt);
        var response=ComicProgress.retry(pulse,()->http.postForObject(BASE+"/page",parts,JsonNode.class));
        if (response==null || response.path("pageNumber").asInt()!=number
                || !version.equals(response.path("modelVersion").asText())) throw new IllegalStateException("证据版本或页码错误");
        if ("cpu".equals(kind) && response instanceof com.fasterxml.jackson.databind.node.ObjectNode cpu) {
            // 降级页仍可修订。恢复 GPU 后应重新取证，不能命中这份 CPU 缓存。
            if (cpu.hasNonNull("fallbackReason")) {
                String fallback=key+"|fallback|"+cpu.path("workerVersion").asText();
                key=HexFormat.of().formatHex(digest.digest(fallback.getBytes(StandardCharsets.UTF_8)));
            }
            cpu.put("evidenceKey",key);
        }
        db.update("""
            INSERT INTO eh_comic_page_cache(gid,page_no,cache_key,kind,evidence) VALUES(?,?,?,?,?)
            ON DUPLICATE KEY UPDATE cache_key=?,evidence=?
            """,gid,number,key,kind,response.toString(),key,response.toString());
        return response;
    }

    public JsonNode runtime(JsonNode change) {
        if(change==null) return http.getForObject(BASE+"/runtime",JsonNode.class);
        return http.postForObject(BASE+"/runtime",change,JsonNode.class);
    }

    JsonNode classify(List<?> pages) {
        return http.postForObject(BASE+"/page-stream",Map.of("pages",pages),JsonNode.class);
    }

    record Part(List<Integer> pages,String text) { }
    /** 分级合并，既限制模型上下文长度，也保证最终引用页均来自实际输入。 */
    JsonNode summarize(List<Part> parts,String version,String segmentPrompt,String finalPrompt,Runnable heartbeat) {
        while (parts.size()>12) {
            var next=new ArrayList<Part>();
            for (int i=0;i<parts.size();i+=12) {
                var batch=parts.subList(i,Math.min(parts.size(),i+12));
                var node=call(batch,false,version,segmentPrompt,heartbeat);
                List<Integer> pages=new ArrayList<>();
                node.path("evidencePages").forEach(p->pages.add(p.asInt()));
                next.add(new Part(pages,node.path("summary").asText()+" "+node.path("plot").asText()));
            }
            parts=next;
        }
        return call(parts,true,version,finalPrompt,heartbeat);
    }

    JsonNode evaluate(JsonNode story,List<Part> segments,Runnable heartbeat) {
        heartbeat.run();
        return ComicProgress.retry(heartbeat,()->http.postForObject(BASE+"/evaluate",Map.of("story",story,"segments",segments),JsonNode.class));
    }

    JsonNode call(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat) {
        return call(parts,last,version,prompt,heartbeat,false);
    }

    JsonNode call(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat,boolean timeline) {
        return request(parts,last,version,prompt,heartbeat,timeline,false,null);
    }

    JsonNode profile(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat,boolean timeline) {
        return request(parts,last,version,prompt,heartbeat,timeline,true,null);
    }

    JsonNode narrative(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat,boolean timeline) {
        return request(parts,last,version,prompt,heartbeat,timeline,true,"v4.3");
    }

    JsonNode timeline(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat,boolean window) {
        return request(parts,last,version,prompt,heartbeat,window,true,"v4.4");
    }

    JsonNode tracked(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat,boolean window) {
        return request(parts,last,version,prompt,heartbeat,window,true,"v4.5");
    }

    JsonNode split(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat,boolean window) {
        return request(parts,last,version,prompt,heartbeat,window,true,"v4.6");
    }

    public JsonNode uploadModel(JsonNode request) {
        return http.postForObject(BASE+"/models/upload",request,JsonNode.class);
    }

    JsonNode compare(String model,List<Part> sample) {
        return http.postForObject(BASE+"/compare",Map.of("model",model,"segments",sample),JsonNode.class);
    }

    JsonNode semanticStory(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat,boolean window) {
        return request(parts,last,version,prompt,heartbeat,window,true,"v4.7");
    }

    JsonNode joint(List<?> items) {
        return http.postForObject(BASE+"/verify-claims",Map.of("items",items,"policy","roles-4"),JsonNode.class);
    }

    JsonNode auditJoint(JsonNode story,List<Part> pages,String reviewer,Runnable heartbeat) {
        var body=new HashMap<String,Object>(Map.of("policy","audit-3","story",story,"segments",pages));
        if(reviewer!=null) body.put("reviewer",reviewer);
        heartbeat.run();
        return ComicProgress.retry(heartbeat,()->http.postForObject(BASE+"/evaluate",body,JsonNode.class));
    }

    JsonNode checkLayers(List<?> items) {
        return http.postForObject(BASE+"/verify-claims",Map.of("items",items,"policy","roles-3"),JsonNode.class);
    }

    JsonNode auditLayers(JsonNode story,List<Part> pages,String reviewer,Runnable heartbeat) {
        var body=new HashMap<String,Object>(Map.of("policy","audit-2","story",story,"segments",pages));
        if(reviewer!=null) body.put("reviewer",reviewer);
        heartbeat.run();
        return ComicProgress.retry(heartbeat,()->http.postForObject(BASE+"/evaluate",body,JsonNode.class));
    }

    JsonNode checkRoles(List<?> items) {
        return http.postForObject(BASE+"/verify-claims",Map.of("items",items,"policy","roles-2"),JsonNode.class);
    }

    JsonNode checkClaims(List<?> items) {
        return http.postForObject(BASE+"/verify-claims",Map.of("items",items),JsonNode.class);
    }

    JsonNode semantic(List<Map<String,String>> items) {
        return http.postForObject(BASE+"/semantic",Map.of("items",items),JsonNode.class);
    }

    private JsonNode request(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat,
                             boolean timeline,boolean profile,String narrative) {
        return request(parts,last,version,prompt,heartbeat,timeline,profile,narrative,null);
    }

    JsonNode request(List<Part> parts,boolean last,String version,String prompt,Runnable heartbeat,
                     boolean timeline,boolean profile,String narrative,String candidate) {
        heartbeat.run();
        Map<String,Object> body=new HashMap<>(Map.of("segments",parts,"final",last,"promptVersion",version,
                "prompt",prompt,"timeline",timeline));
        if(candidate!=null) body.put("candidate",candidate);
        if(profile) body.put("profileVersion",ComicProfiles.VERSION);
        if(narrative!=null) body.put("narrativeVersion",narrative);
        var result=ComicProgress.retry(heartbeat,()->http.postForObject(BASE+"/summary",body,JsonNode.class));
        Set<Integer> pages=new HashSet<>();
        parts.forEach(p->pages.addAll(p.pages()));
        if(result==null || result.path("summary").asText("").isBlank() || result.path("evidencePages").isEmpty())
            throw new IllegalArgumentException("证据不足");
        for(var p:result.path("evidencePages")) if(!p.isIntegralNumber() || !pages.contains(p.asInt())) throw new IllegalArgumentException("页码不符");
        for(var event:result.path("events")) if(!pages.contains(event.path("page").asInt()))
            throw new IllegalArgumentException("事件引用无效");
        if(narrative!=null && !narrative.equals(result.path("narrativeVersion").asText()))
            throw new IllegalStateException("剧情生成策略版本已变化");
        if(profile) {
            if(!ComicProfiles.VERSION.equals(result.path("profileVersion").asText())
                    || (last && result.path("detailedSummary").asText("").isBlank()))
                throw new IllegalStateException("Image AI 未返回 V3 结构化结果");
            if(timeline) ComicProfiles.validateWindow(result,pages);
        }
        return result;
    }
}
