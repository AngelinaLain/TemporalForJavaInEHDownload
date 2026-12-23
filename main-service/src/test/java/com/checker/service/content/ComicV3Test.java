package com.checker.service.content;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.RestTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComicV3Test {
    final ObjectMapper json=new ObjectMapper();

    ObjectNode window(int page) {
        var n=json.createObjectNode().put("summary","两位朋友在车站碰面").put("profileVersion",ComicProfiles.VERSION)
                .put("modelVersion","local");
        n.putArray("events").addObject().put("page",page).put("action","一起乘车");
        n.putArray("facets").addObject().put("page",page).put("kind","setting").put("value"," 车站 ");
        n.putArray("links").addObject().put("page",page).put("source","小林").put("target","小陈").put("relation","朋友");
        n.putArray("evidencePages").add(page);
        return n;
    }

    @Test void preserveRareEventsAndRejectBadCitations() {
        var f=new ComicFeatures(json,json.createObjectNode().put("plot","出发"));
        f.chapter(1,List.of(1,2),window(2));
        f.chapter(2,List.of(6),window(6));
        var doc=f.finish(json.createArrayNode().add("旅行"),null);
        assertEquals(2,doc.path("facets").size());
        assertEquals("[2,6]",doc.at("/facets/0/evidencePages").toString());
        assertEquals("车站",doc.at("/featureTexts/setting").asText());
        assertEquals("旅行",doc.at("/featureTexts/tags").asText());
        assertTrue(doc.at("/featureTexts/chapter-1").asText().contains("一起乘车"));
        assertEquals("小陈",doc.at("/facets/1/target").asText());
        var linkOnly=window(1);
        ((ObjectNode)linkOnly.at("/links/0")).put("page",2);
        var merged=ComicNarrative.reduce(linkOnly);
        assertTrue(merged.pages().contains(2));
        assertTrue(merged.text().contains("小林与小陈"));
        var wrong=window(1);
        ((ObjectNode)wrong.at("/links/0")).put("page",999);
        assertThrows(IllegalArgumentException.class,()->f.chapter(1,List.of(1),wrong));
        var api=mock(RestTemplate.class);
        when(api.postForObject(eq(ComicEvidence.BASE+"/summary"),any(),eq(JsonNode.class))).thenReturn(wrong);
        assertThrows(IllegalArgumentException.class,()->new ComicEvidence(api,null,json).profile(
            List.of(new ComicEvidence.Part(List.of(1),"出发")),false,"1","",()->{},true));
    }

    @Test void onlyPublishCompleteNormalizedBatches() throws Exception {
        var ai=mock(ComicEvidence.class);
        var profiles=new ComicProfiles(json,null,ai);
        var texts=json.createObjectNode();
        for(int i=0;i<35;i++) texts.put("chapter-"+i,"车站");
        var model=json.createObjectNode().put("available",false).put("version","m");
        assertEquals("PENDING",profiles.embed(texts,model,()->{}).path("status").asText());
        verifyNoInteractions(ai);
        model.put("available",true);
        when(ai.semantic(anyList())).thenAnswer(inv->{
            List<Map<String,String>> batch=inv.getArgument(0);
            assertTrue(batch.size()<=32);
            var result=json.createObjectNode().put("modelVersion","m").put("dimension",2).put("normalized",true);
            var arr=result.putArray("results");
            for(var item:batch) arr.addObject().put("id",item.get("id")).putArray("embedding").add(0.6).add(0.8);
            return result;
        });
        var result=profiles.embed(texts,model,()->{});
        assertEquals("READY",result.path("status").asText());
        assertEquals(35,result.path("embeddings").size());
        verify(ai,times(2)).semantic(anyList());
        var invalid=json.readTree("""
                {"normalized":true,"dimension":2,"modelVersion":"m","results":[]}
                """);
        doReturn(invalid).when(ai).semantic(anyList());
        assertEquals("RETRY",profiles.embed(texts,model,()->{}).path("status").asText());
        model.put("version","different");
        var failed=profiles.embed(texts,model,()->{});
        assertEquals("RETRY",failed.path("status").asText());
        assertFalse(failed.has("embeddings"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="VISUAL_TEST_JDBC_URL",matches="jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/visual_test.*")
    void searchableOnlyWhenAcceptedAndRetractable() throws Exception {
        var ds=new DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"),"root",System.getenv("VISUAL_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var db=new JdbcTemplate(ds);
        var prompts=new ComicPromptService(db);
        var queue=new ComicQueue(db,null,prompts);
        var metadata=new ComicMetadata(db,null,null,null,null,null);
        var ai=mock(ComicEvidence.class);
        var profiles=new ComicProfiles(json,db,ai);
        long gid=System.currentTimeMillis();
        db.update("INSERT INTO eh_galleries(gid,filename,summary,tags) VALUES(?,'book.cbz','旧文',JSON_ARRAY('旅行'))",gid);
        assertEquals(1,queue.submit(gid,"STANDARD","zh","auto",false,null,3,"mixed"));
        String firstRun=db.queryForObject("SELECT run_id FROM eh_comic_content WHERE gid=?",String.class,gid);
        var caps=json.readTree("""
            {"llm":{"version":"local"},"auditVersion":"test","profileVersion":"comic-v3.1"}
            """);
        var story=window(1).put("detailedSummary","两人相约出发").put("plot","一起旅行");
        when(ai.profile(anyList(),eq(false),anyString(),anyString(),any(),eq(true))).thenReturn(window(1));
        // A failed book-level request must not invalidate an already verified chapter.
        when(ai.profile(anyList(),eq(true),anyString(),anyString(),any(),eq(false)))
            .thenThrow(new org.springframework.web.client.HttpServerErrorException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE))
            .thenReturn(story);
        var interrupted=new ComicNarrative.Stats();
        interrupted.profile=true;
        interrupted.size=interrupted.selected=1;
        assertThrows(org.springframework.web.client.HttpServerErrorException.class,()->
            new ComicNarrative(ai,db,json).generate(gid,firstRun,
                List.of(new ComicEvidence.Part(List.of(1),"约定")),prompts.active(),caps,interrupted,Set.of(),()->{}));
        db.update("UPDATE eh_comic_content SET status='FAILED',stage='FINAL',stage_attempt=3 WHERE gid=?",gid);
        var partial=profiles.read(gid,firstRun,false);
        assertTrue(partial.path("partial").asBoolean());
        assertEquals("车站",partial.at("/featureTexts/setting").asText());
        assertThrows(IllegalArgumentException.class,()->profiles.read(gid+1,firstRun,false));
        assertThrows(IllegalArgumentException.class,()->profiles.read(gid,null,false));
        assertThrows(IllegalArgumentException.class,()->profiles.rebuild(gid,firstRun));
        assertEquals(1,queue.resume(gid,firstRun));
        assertEquals(0,queue.resume(gid,firstRun));
        String run=db.queryForObject("""
            SELECT run_id FROM eh_comic_content WHERE gid=? AND status='QUEUED' AND stage IS NULL AND stage_attempt=1
              AND mode='STANDARD' AND lang='zh' AND direction='auto' AND algorithm_version=3 AND orientation='mixed'
            """,String.class,gid);
        assertNotEquals(firstRun,run);
        assertEquals("HISTORICAL",profiles.read(gid,firstRun,false).path("status").asText());
        var stats=new ComicNarrative.Stats();
        stats.profile=true;
        stats.size=stats.selected=1;
        var result=new ComicNarrative(ai,db,json).generate(gid,run,
            List.of(new ComicEvidence.Part(List.of(1),"约定")),prompts.active(),caps,stats,Set.of(),()->{});
        verify(ai,times(1)).profile(anyList(),eq(false),anyString(),anyString(),any(),eq(true));
        profiles.create(gid,run,result.story(),result.quality(),caps,prompts.active().version(),"STANDARD",()->{});
        db.update("UPDATE eh_comic_content SET status='DRAFT',draft=?,quality=? WHERE gid=?",
            result.story().toString(),result.quality().toString(),gid);
        assertEquals("PENDING",profiles.read(gid,run,false).at("/vectors/status").asText());
        assertThrows(IllegalArgumentException.class,()->profiles.read(gid,null,false));
        var choice=new ComicMetadata.Decision(run,"已校对",false,false,true);
        metadata.decide(gid,choice,false);
        var accepted=profiles.read(gid,null,false);
        assertEquals("已校对",accepted.path("summary").asText());
        assertTrue(accepted.path("manuallyEdited").asBoolean());
        assertEquals("车站",accepted.at("/featureTexts/setting").asText());
        assertEquals("一起乘车",accepted.at("/chapters/0/events/0/action").asText());
        assertEquals("旅行",accepted.at("/tags/0").asText());
        metadata.updateVectors(gid,run,"{\"status\":\"READY\",\"embeddings\":{\"test\":[1]}}");
        assertTrue(profiles.read(gid,null,true).at("/vectors/embeddings").isObject());
        assertFalse(profiles.read(gid,null,false).at("/vectors/embeddings").isObject());
        metadata.decide(gid,choice,true);
        assertThrows(IllegalArgumentException.class,()->profiles.read(gid,null,false));
        assertThrows(IllegalArgumentException.class,()->metadata.updateVectors(gid,run,"{}"));
        var changes=profiles.changes(0,100).stream().filter(r->run.equals(r.get("runId"))).toList();
        assertEquals(List.of("UPSERT","UPSERT","DELETE"),changes.stream().map(r->r.get("operation")).toList());
        long cursor=((Number)changes.get(1).get("revision")).longValue();
        assertEquals("DELETE",profiles.changes(cursor,1).get(0).get("operation"));
        assertEquals(1,queue.submit(gid,"STANDARD","zh","auto",true,null,3,"mixed"));
        assertEquals("HISTORICAL",profiles.read(gid,run,false).path("status").asText());
    }
}
