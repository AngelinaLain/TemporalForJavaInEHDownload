package com.checker.service.content;

import com.checker.dao.dedupe.EmbeddingCodec;
import com.checker.dedupe.GalleryVisualMatching.Vectors;
import com.checker.dto.GalleryPageFingerprint;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.HttpClientErrorException;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComicV4Test {
    private final ObjectMapper json=new ObjectMapper();

    ObjectNode page(String... lines) {
        var p=json.createObjectNode().put("pageNumber",1).put("evidenceKey","a".repeat(64));
        for(String s:lines) p.withArray("blocks").addObject().put("text",s).put("accepted",true);
        return p;
    }

    @Test void keepDisputedDialogueEvenIfBothClassifiersObject() {
        var p=page("明天在车站见","淘宝搜索店铺");
        ((ObjectNode)p.at("/blocks/0")).put("bubbleId","b");
        new ComicPurity().apply(p,true);
        var role=json.createObjectNode().put("template",true);
        role.putObject("cosmo").put("label","advertisement");
        ComicPageRoles.decide(p,role,true);
        assertFalse(p.get("nonStory").asBoolean());
        assertTrue(role.get("review").asBoolean());
        assertTrue(role.get("mixed").asBoolean());
        assertTrue(ComicPages.dialogue(p).contains("车站"));
        assertFalse(ComicPages.dialogue(p).contains("淘宝"));
        p.put("manualExclude",true);
        ComicPageRoles.decide(p,role,true);
        assertTrue(p.get("nonStory").asBoolean());
        for(var item:List.of(page("本组自行发布外流资源","请联系我们"),page("淘宝搜索店铺","备注有优惠哦"),page("招募嵌字"))) {
            var r=json.createObjectNode();
            r.putObject("cosmo").put("label","story");
            ComicPageRoles.decide(item,r,false);
            assertFalse(item.get("nonStory").asBoolean());
            r.put("visual",r.path("cue").asText()).put("narrative","absent");
            ComicPageRoles.decide(item,r,false);
            assertTrue(item.get("nonStory").asBoolean());
            item.put("manualInclude",true);
            ComicPageRoles.decide(item,r,false);
            assertFalse(item.get("nonStory").asBoolean());
        }
        var ordinary=page("车站");
        ComicPageRoles.decide(ordinary,role,false);
        assertFalse(ordinary.get("nonStory").asBoolean());
        assertTrue(role.path("disagrees").asBoolean());
    }

    @Test void visualDisagreementOrMissingEvidenceCannotDiscardPages() {
        for(String state:List.of("present","uncertain","")) {
            var p=page("淘宝搜索店铺");
            new ComicPurity().apply(p,true);
            var role=json.createObjectNode().put("visual","advertisement").put("narrative",state);
            ComicPageRoles.decide(p,role,true);
            assertFalse(p.path("nonStory").asBoolean());
            assertTrue(role.path("review").asBoolean());
        }
        for(String flag:List.of("degraded","truncated","manualInclude")) {
            var p=page("招募翻译").put(flag,true);
            var role=json.createObjectNode().put("visual","recruitment").put("narrative","absent");
            ComicPageRoles.decide(p,role,false);
            assertFalse(p.path("nonStory").asBoolean());
        }
        var opening=page("我的名字叫小光","我是候补生");
        var role=json.createObjectNode().put("visual","advertisement").put("narrative","absent");
        role.putObject("cosmo").put("label","advertisement").put("confidence",.98);
        new ComicPurity().apply(opening,true);
        ComicPageRoles.decide(opening,role,true);
        assertFalse(opening.path("nonStory").asBoolean());
        assertTrue(ComicPages.dialogue(opening).contains("小光"));
    }

    @Test void silentNarrationAndContinuityProtectStory() {
        for(String kind:List.of("panels","neighbors","narration","manual","silent")) {
            var p=page("淘宝搜索店铺");
            var r=json.createObjectNode().put("visual","advertisement").put("narrative","absent");
            switch(kind) {
                case "panels" -> { for(int i=0;i<2;i++) p.withArray("regions").addObject().put("kind","panel"); }
                case "neighbors" -> r.put("prevStory",true).put("nextStory",true);
                case "narration","manual" -> p.withArray("blocks").addObject().put("accepted",true).put("kind",kind)
                        .put("manual",kind.equals("manual")).put("text","那一天我们离开了车站");
                case "silent" -> r.put("visual","silent");
            }
            new ComicPurity().apply(p,true);
            ComicPageRoles.decide(p,r,true);
            assertFalse(p.path("nonStory").asBoolean(),kind);
            assertFalse(ComicPages.dialogue(p).contains("淘宝"));
        }
    }

    @Test void separateSupplementsFromAdsAndPreserveMetadata() {
        Map.of("后记 感谢阅读","afterword","翻译：甲 嵌字：乙","credits","本组自行发布外流资源","notice",
                "人物介绍 小光","characters","测试群 翻譯 N2以上","recruitment","淘宝搜索店铺","advertisement")
                .forEach((text,kind)->{
                    var p=page(text);
                    var r=json.createObjectNode().put("visual",kind).put("narrative","absent");
                    assertTrue(ComicPagePolicy.needsReview(p,r));
                    ComicPageRoles.decide(p,r,false);
                    assertEquals(kind,r.path("category").asText());
                    if(Set.of("recruitment","advertisement").contains(kind)) assertEquals("exclude",r.path("action").asText());
                    else {
                        assertEquals(text,r.path("metadataText").asText());
                        assertEquals(kind.equals("characters")?"keep":"supplement",r.path("action").asText());
                    }
                });
    }

    @Test void protectPlainDiaryAndFilterOnlyTheShopBlock() {
        var purity=new ComicPurity();
        var p=page("今天终于回家了。","淘宝搜索店铺");
        ((ObjectNode)p.at("/blocks/0")).putArray("box").add(.2).add(.02).add(.6).add(.10);
        for(int n=1;n<=3;n++) purity.scan(p.put("pageNumber",n));
        purity.apply(p,true,true);
        var r=json.createObjectNode().put("visual","advertisement").put("narrative","absent");
        ComicPageRoles.decide(p,r,true);
        assertEquals("mixed",r.get("category").asText());
        assertFalse(p.path("nonStory").asBoolean());
        assertTrue(ComicPages.dialogue(p).contains("回家"));
        assertFalse(ComicPages.dialogue(p).contains("淘宝"));
    }

    @Test void keepCountsAsEvidenceButNotAsCastOrDialogue() {
        var p=page("one","two","我的","名字叫","小光","four","three","one","two","距离出发还有四天！！","ふう","不能确认");
        for(int i:List.of(2,3,4)) ((ObjectNode)p.at("/blocks/"+i)).put("bubbleId","r3");
        ((ObjectNode)p.at("/blocks/11")).put("review",true);
        ComicPageRoles.decide(p,json.createObjectNode(),false);
        assertEquals(6,p.at("/ocrLayers/rhythm").asInt());
        assertEquals(1,p.at("/ocrLayers/sound").asInt());
        String words=ComicPages.dialogue(p);
        assertTrue(words.contains("对白：我的名字叫小光"));
        assertTrue(words.contains("还有四天"));
        assertTrue(words.contains("存疑：不能确认"));
        assertFalse(words.contains("one") || words.contains("r3") || words.contains("ふう"));
        assertTrue(p.at("/blocks/0/accepted").asBoolean());
        assertFalse(p.at("/blocks/0").has("filterReason"));
        ((ObjectNode)p.at("/blocks/0")).put("manual",true);
        ComicOcrLayers.classify(p);
        assertTrue(ComicPages.dialogue(p).contains("人工修订：one"));
        var ordinary=page("one","two","three","Four days left!");
        ComicOcrLayers.classify(ordinary);
        assertTrue(ComicPages.dialogue(ordinary).contains("one"));
    }

    @Test void draftRequiresPageBackedMaterialAndNeverCopiesRawOcr() {
        var service=new ComicNarrative(null,null,json);
        var p=new ComicV3Test().window(3).put("fallback",true).put("summary","[-/r1] 不可信原文");
        ((ObjectNode)p.at("/events/0")).put("page",42);
        assertNull(service.reviewDraft(List.of(p),"local","422"));
        var draft=service.reviewDraft(List.of(p,new ComicV3Test().window(6)),"local","422");
        assertTrue(draft.get("fallback").asBoolean());
        assertFalse(draft.toString().contains("不可信原文"));
        assertEquals("[6]",draft.get("evidencePages").toString());
        var stats=new ComicNarrative.Stats();
        stats.v4=true;
        var grade=service.grade(draft,null,List.of(),stats,1,0);
        assertTrue(grade.get("requiresReview").asBoolean());
        assertTrue(grade.get("finalFallback").asBoolean());
    }

    @Test void rejectInvalidShadowBatch() {
        var result=json.createObjectNode().put("version","test").put("mode","shadow");
        var p=result.putArray("results").addObject().put("number",1).put("label","story").put("confidence",1);
        var scores=p.putObject("scores");
        for(String key:List.of("advertisement","cover","story","textstory","first-page","credits","art","text","back_cover"))
            scores.put(key,"story".equals(key)?1:0);
        ComicPageRoles.validate(result,"test",List.of(1));
        assertThrows(IllegalArgumentException.class,()->ComicPageRoles.validate(result,"test",List.of(2)));
        scores.put("story",Double.NaN);
        assertThrows(IllegalArgumentException.class,()->ComicPageRoles.validate(result,"test",List.of(1)));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="VISUAL_TEST_JDBC_URL",matches="jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/visual_test.*")
    void templateLibraryAndRejectedOpeningSurviveRetry() throws Exception {
        var ds=new DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"),"root",System.getenv("VISUAL_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var tx=new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds);
        var status=tx.getTransaction(null);
        try {
            exerciseV4(new JdbcTemplate(ds));
        } finally {
            tx.rollback(status);
        }
    }

    private void exerciseV4(JdbcTemplate db) throws Exception {
        var prompts=new ComicPromptService(db);
        var queue=new ComicQueue(db,null,prompts);
        var ai=mock(ComicEvidence.class);
        var details=new ComicPages(db,queue,json);
        var roles=new ComicPageRoles(db,json,details,ai,null,null);
        long gid=System.currentTimeMillis()*10;
        String full="87654321fedcba98",center="abcd1234abcd1234";
        float[] v=new float[384];
        v[0]=1;
        for(int i=0;i<5;i++) {
            db.update("INSERT INTO eh_galleries(gid,filename,duplicate_of_gid) VALUES(?,'v4.cbz',?)",gid+i,
                    i==3?Long.valueOf(gid+1):i==4?Long.valueOf(gid):null);
            db.update("""
                    INSERT INTO eh_gallery_page_hashes(gid,page_index,source,perceptual_hash,center_hash,algorithm_version)
                    VALUES(?,0,'ARCHIVE',?,?,2)
                    """,gid+i,i==2?"87654321fedcba99":full,center);
        }
        db.update("""
                INSERT INTO eh_gallery_page_embeddings(gid,page_index,model_name,model_version,dimensions,embedding,source_fingerprint)
                VALUES(?,0,'dinov2','test',384,?,SHA2(?,256))
                """,gid+1,EmbeddingCodec.encode(v),full+":"+center+":2");
        var fp=GalleryPageFingerprint.builder().pageIndex(0).perceptualHash(full).centerHash(center).build();
        var match=ComicPageLibrary.lookup(db,gid,Map.of(1,fp),new Vectors("test",Map.of(0,v))).get(1);
        assertEquals(Set.of(gid+1,gid+2),match.works);
        assertEquals(Set.of(gid+1),match.confirmed);
        assertTrue(match.template());
        assertEquals(1,queue.submit(gid,"STANDARD","zh","auto",false,null,4,"mixed"));
        String run=db.queryForObject("SELECT run_id FROM eh_comic_content WHERE gid=?",String.class,gid);
        for(int n=1;n<=6;n++) {
            var p=page("车站").put("pageNumber",n);
            ComicPageRoles.decide(p,json.createObjectNode(),false);
            details.save(gid,run,n,p,"");
            roles.save(gid,run,n,p,"车站"+n,"{\"events\":[\"乘车出发\"]}");
        }
        var caps=json.readTree("{\"llm\":{\"version\":\"local\"},\"auditVersion\":\"test\"}");
        var result=new ComicV3Test().window(6);
        when(ai.profile(anyList(),eq(false),anyString(),anyString(),any(),eq(true)))
                .thenThrow(new HttpClientErrorException(HttpStatus.UNPROCESSABLE_ENTITY)).thenReturn(result);
        when(ai.profile(anyList(),eq(true),anyString(),anyString(),any(),eq(false)))
                .thenReturn(result.deepCopy().put("detailedSummary","车站出发"));
        var stats=new ComicNarrative.Stats();
        stats.profile=stats.v4=true;
        stats.size=stats.selected=6;
        var draft=new ComicNarrative(ai,db,json).generate(gid,run,roles.parts(gid,run),prompts.active(),caps,stats,Set.of(),()->{});
        assertEquals(1,draft.quality().at("/pageStream/fallbacks").asInt());
        assertTrue(draft.quality().path("requiresReview").asBoolean());
        var first=json.readTree(db.queryForObject("SELECT story FROM eh_comic_chapter WHERE run_id=? AND chapter_no=1",String.class,run));
        ComicProfiles.validateWindow(first,Set.of(1,2,3,4,5));
        assertTrue(first.path("fallback").asBoolean());
        assertEquals("乘车出发",first.at("/events/0/action").asText());
        assertEquals(5,first.path("evidencePages").size());
        assertEquals(6,((List<?>)details.overview(gid,run).get("roles")).size());
        var v43=new ComicNarrative.Stats();
        v43.profile=v43.v4=v43.v43=true;
        v43.size=v43.selected=6;
        var chapter=new ComicV3Test().window(1);
        chapter.putObject("qualityReport").putArray("repaired").add("summary");
        when(ai.narrative(anyList(),eq(false),anyString(),anyString(),any(),eq(true)))
                .thenReturn(chapter,new ComicV3Test().window(6));
        when(ai.narrative(anyList(),eq(true),anyString(),anyString(),any(),eq(false)))
                .thenThrow(new HttpClientErrorException(HttpStatus.UNPROCESSABLE_ENTITY));
        var retry=new ComicNarrative(ai,db,json).generate(gid,run,roles.parts(gid,run),prompts.active(),caps,v43,Set.of(),()->{});
        assertTrue(retry.quality().path("finalFallback").asBoolean());
        assertEquals(1,retry.quality().at("/purity/repaired/summary").asInt());
        assertEquals("v4.3",retry.quality().path("qualityVersion").asText());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM eh_comic_stage_cache WHERE gid=? AND result->>'$.fallback'='true'",Integer.class,gid));
        db.update("UPDATE eh_comic_content SET status='REVIEW' WHERE gid=?",gid);
        assertEquals(1,details.correct(gid,new ComicPages.Correction(run,1,Map.of("@includePage","-1"))));
        assertTrue(details.prepare(gid,1,page("车站"),false,"rtl").path("manualExclude").asBoolean());
        assertEquals(4,db.queryForObject("SELECT algorithm_version FROM eh_comic_content WHERE gid=?",Integer.class,gid));
        assertEquals(6,roles.parts(gid,run).size());
    }
}
