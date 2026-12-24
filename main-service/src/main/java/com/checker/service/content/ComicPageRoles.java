package com.checker.service.content;

import com.checker.dedupe.PerceptualHash;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.service.dedupe.VisualFingerprintService;
import com.checker.service.dedupe.VisualIndexService;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

@Service
@RequiredArgsConstructor
@lombok.extern.slf4j.Slf4j
class ComicPageRoles {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ComicPages details;
    private final ComicEvidence ai;
    private final VisualFingerprintService hashes;
    private final VisualIndexService indexes;
    private static final Set<String> LABELS=Set.of("advertisement","cover","story","textstory","first-page",
            "credits","art","text","back_cover");
    private static final Pattern SHOP=Pattern.compile("(淘宝|淘寶|天猫|京东)(搜索|搜尋|搜店|店铺|店鋪)|(?:搜索|搜尋)店[铺鋪]|(?:备注|備註).{0,12}(优惠|優惠)");
    private static final Pattern GROUP=Pattern.compile("汉化组|漢化組|翻译组|翻譯組|本组自行|本組自行");
    private static final Pattern NOTICE=Pattern.compile("声明|聲明|外流|联系我们|聯絡我們|发布|發佈|严禁转载|禁止转载");
    private static final Pattern HIRING=Pattern.compile("招募.{0,15}(翻译|翻譯|嵌字|校对|汉化|漢化)");

    private record Input(int number,String jpeg,String text) {}
    private static String raw(JsonNode detail) {
        var text=new StringJoiner("\n");
        for(var b:detail.path("blocks")) text.add(b.path("text").asText(""));
        return text.toString();
    }

    Map<Integer,ObjectNode> prepare(long gid,String run,ZipFile zip,List<ZipEntry> entries,List<Integer> selected,
                                    JsonNode caps,Runnable pulse) throws Exception {
        ComicProgress.phase(pulse,"TEMPLATES",0,selected.size());
        var samples=hashes.find(gid);
        var vectors=indexes.vectors(gid,samples);
        var byName=new HashMap<String,GalleryPageFingerprint>();
        for(var p:samples) if("ARCHIVE".equals(p.getSource())) byName.put(p.getPageName(),p);
        var pages=new TreeMap<Integer,GalleryPageFingerprint>();
        int done=0;
        for(int n:selected) {
            if(done++%16==0) ComicProgress.phase(pulse,"TEMPLATES",done-1,selected.size());
            var entry=entries.get(n-1);
            var hash=byName.get(entry.getName());
            if(hash==null && entry.getSize()<=20*1024*1024) {
                try(var in=zip.getInputStream(entry)) {
                    hash=PerceptualHash.fingerprint(in,gid,-n,entry.getName(),"ARCHIVE");
                } catch(IOException | IllegalArgumentException unreadable) {
                    log.warn("V4 页面指纹不可用 gid={} page={}",gid,n);
                }
            }
            if(hash!=null) pages.put(n,hash);
        }
        var matches=ComicPageLibrary.lookup(db,gid,pages,vectors);
        var roles=new TreeMap<Integer,ObjectNode>();
        for(int n:selected) {
            var role=json.createObjectNode().put("mode","shadow");
            var hash=pages.get(n);
            if(hash!=null) role.put("hash",hash.getPerceptualHash()).put("center",hash.getCenterHash());
            var match=matches.get(n);
            role.put("works",match==null?0:match.works.size()).put("dino",match==null?0:match.confirmed.size())
                    .put("template",match!=null && match.template());
            roles.put(n,role);
        }
        var cap=caps.path("pageStream");
        if(!cap.path("available").asBoolean() || cap.path("version").asText().isBlank()) return roles;
        // Two neighbouring pages on either side provide context across batch boundaries.
        for(int start=0;start<selected.size();start+=20) {
            ComicProgress.phase(pulse,"ROLES",start,selected.size());
            var batch=new ArrayList<Input>();
            for(int n:selected.subList(Math.max(0,start-2),Math.min(start+22,selected.size()))) {
                try {
                    var image=ComicArchive.jpeg(zip,entries.get(n-1),null,384);
                    var text=ComicAnalysis.limit(raw(details.detail(gid,run,n)),1600);
                    batch.add(new Input(n,Base64.getEncoder().encodeToString(image),text));
                } catch(IOException | IllegalArgumentException unreadable) {
                    log.warn("V4 缩略图不可用 gid={} page={}",gid,n);
                }
            }
            if(batch.isEmpty()) continue;
            try {
                String version=cap.get("version").asText();
                var key=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(json.writeValueAsBytes(List.of("page-stream",version,batch))));
                var cached=db.queryForList("SELECT result FROM eh_comic_stage_cache WHERE gid=? AND cache_key=?",
                        String.class,gid,key);
                var response=cached.isEmpty()?ai.classify(batch):json.readTree(cached.get(0));
                validate(response,version,batch.stream().map(Input::number).toList());
                if(cached.isEmpty() && !response.hasNonNull("fallbackReason")) db.update("""
                        INSERT INTO eh_comic_stage_cache(gid,cache_key,result) VALUES(?,?,?)
                        ON DUPLICATE KEY UPDATE result=VALUES(result)
                        """,gid,key,response.toString());
                var core=selected.subList(start,Math.min(start+20,selected.size()));
                for(var row:response.get("results")) {
                    int n=row.get("number").asInt();
                    if(core.contains(n)) {
                        var role=roles.get(n).put("version",version).put("cached",!cached.isEmpty())
                                .put("device",response.path("device").asText(cap.path("device").asText()));
                        if(response.hasNonNull("fallbackReason")) role.put("fallback",true);
                        role.set("cosmo",row);
                    }
                }
            } catch(RestClientException | IllegalArgumentException | IOException unavailable) {
                log.warn("CoSMo 旁路不可用 gid={} offset={} cause={}",gid,start,ComicProgress.reason(unavailable));
                break;
            }
        }
        return roles;
    }

    static void validate(JsonNode response,String version,List<Integer> pages) {
        if(response==null || !"shadow".equals(response.path("mode").asText())
                || !version.equals(response.path("version").asText()) || !response.path("results").isArray()
                || response.get("results").size()!=pages.size()) throw new IllegalArgumentException("分类版本或数量错误");
        int i=0;
        for(var row:response.get("results")) {
            var scores=row.path("scores");
            String label=row.path("label").asText();
            if(!row.path("number").isIntegralNumber() || row.get("number").asLong()!=pages.get(i++)
                    || !LABELS.contains(label) || scores.size()!=9 || !row.path("confidence").isNumber())
                throw new IllegalArgumentException("分类页码或类别错误");
            double sum=0, top=row.get("confidence").asDouble();
            for(String name:LABELS) {
                double v=scores.path(name).asDouble(-1);
                if(!scores.path(name).isNumber() || !Double.isFinite(v) || v<0 || v>1 || v>top+1e-5)
                    throw new IllegalArgumentException("分类分数错误");
                sum+=v;
            }
            if(!Double.isFinite(top) || Math.abs(sum-1)>.001 || Math.abs(scores.get(label).asDouble()-top)>1e-5)
                throw new IllegalArgumentException("分类置信度错误");
        }
    }

    static void decide(ObjectNode page,ObjectNode role,boolean clipExcluded) {
        boolean baseline=page.path("nonStory").asBoolean();
        String text=Normalizer.normalize(raw(page),Normalizer.Form.NFKC).replaceAll("(?U)\\s+","");
        boolean notice=GROUP.matcher(text).find() && NOTICE.matcher(text).find();
        boolean ad=SHOP.matcher(text).find() || HIRING.matcher(text).find();
        boolean dialogue=false;
        for(var b:page.path("blocks")) {
            if(!b.path("accepted").asBoolean() || b.path("text").asText("").isBlank()) continue;
            String line=b.path("text").asText("").replaceAll("(?U)\\s+","");
            if(b.path("manual").asBoolean() || (("bubble".equals(b.path("kind").asText())
                    || !b.path("bubbleId").asText("").isBlank()) && !SHOP.matcher(line).find()
                    && !HIRING.matcher(line).find() && !GROUP.matcher(line).find() && !NOTICE.matcher(line).find()))
                dialogue=true;
        }
        boolean manual=page.path("manualInclude").asBoolean() || page.path("manualExclude").asBoolean();
        // CoSMo and recurrence are advisory only. Never veto a dialogue page from CLIP alone.
        boolean excluded=manual?page.path("manualExclude").asBoolean():!dialogue && (baseline || ad || notice);
        if(excluded) {
            if(manual || ad || notice) page.put("excludeReason",manual?"人工排除":ad?"店铺或招募信息":"汉化发布声明");
        } else page.remove("excludeReason");
        page.put("nonStory",excluded);
        String label=role.path("cosmo").path("label").asText("");
        boolean disagrees=switch(label) {
            case "story","textstory","first-page" -> baseline;
            case "advertisement","credits","back_cover","cover" -> !baseline;
            default -> false;
        };
        boolean mixed=dialogue && (notice || ad || baseline);
        if(mixed && !manual) {
            int filtered=page.path("filteredBlocks").asInt();
            for(var b:page.path("blocks")) {
                if(!b.path("accepted").asBoolean() || b.path("manual").asBoolean()) continue;
                String s=b.path("text").asText("").replaceAll("(?U)\\s+","");
                if(SHOP.matcher(s).find() || HIRING.matcher(s).find()
                        || (notice && (GROUP.matcher(s).find() || NOTICE.matcher(s).find()))) {
                    ((ObjectNode)b).put("accepted",false).put("filterReason","宣传或发布声明");
                    filtered++;
                }
            }
            page.put("filteredBlocks",filtered);
        }
        role.put("clipExcluded",clipExcluded).put("baseline",baseline).put("excluded",excluded).put("manual",manual)
                .put("disagrees",disagrees).put("mixed",mixed)
                .put("review",!manual && (mixed || disagrees || role.path("template").asBoolean() || baseline!=excluded))
                .put("signal",ad?"店铺或招募":notice?"汉化声明":role.path("template").asBoolean()?"跨作品重复":clipExcluded?"CLIP 非正文":"");
        page.set("v4",role);
    }

    void save(long gid,String run,int n,ObjectNode page,String dialogue,String scene) {
        JsonNode role=page.get("v4");
        db.update("""
                INSERT INTO eh_comic_v4_evidence(run_id,gid,page_no,perceptual_hash,center_hash,role_json,dialogue,scene,included)
                VALUES(?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE perceptual_hash=VALUES(perceptual_hash),
                center_hash=VALUES(center_hash),role_json=VALUES(role_json),dialogue=VALUES(dialogue),
                scene=VALUES(scene),included=VALUES(included)
                """,run,gid,n,role.path("hash").asText(null),role.path("center").asText(null),role.toString(),dialogue,
                scene.isEmpty()?null:scene,!page.path("nonStory").asBoolean() && (!dialogue.isBlank() || !scene.isBlank()));
    }

    List<ComicEvidence.Part> parts(long gid,String run) {
        return db.query("""
                SELECT page_no,dialogue,scene FROM eh_comic_v4_evidence
                WHERE gid=? AND run_id=? AND included=1 ORDER BY page_no
                """,(rs,i)->{
            String text=rs.getString(2),scene=rs.getString(3);
            return new ComicEvidence.Part(List.of(rs.getInt(1)),(text.isBlank()?"":"原文 "+ComicAnalysis.limit(text,900))
                    +(scene==null?"":"\n画面 "+ComicAnalysis.limit(scene,550)));
        },gid,run);
    }
}
