package com.checker.service.content;

import com.checker.service.content.ComicEvidence.Part;
import com.fasterxml.jackson.databind.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.ResourceAccessException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComicV2Test {
    final ObjectMapper json=new ObjectMapper();
    final List<Part> pages=List.of(new Part(List.of(1),"借伞"),new Part(List.of(6),"还伞"));

    JsonNode audit(int page) {
        return json.valueToTree(Map.of("modelVersion","test","facts","supported","cast","absent",
                "omissions",false,"mixedStories",false,"sceneOnly",false,"noisy",false,
                "reason","还伞","evidencePages",List.of(page)));
    }

    @Test void preserveFallbackAndExcludeSoundEffects() throws Exception {
        var data=json.readTree("""
                {"workerVersion":"cpu-x","fallbackReason":"cooldown","backend":"cpu",
                 "blocks":[{"id":"t1","kind":"sfx","text":"砰","accepted":true},
                           {"id":"t2","kind":"bubble","text":"下雨了","accepted":true,"score":0.82}]}
                """);
        var page=new ComicPages(null,null,json).prepare(1,1,data,false,"auto");
        assertTrue(page.path("degraded").asBoolean());
        assertEquals("cpu",page.path("backend").asText());
        assertEquals(.82,page.path("blocks").get(1).path("score").asDouble());
        assertFalse(ComicPages.dialogue(page).contains("砰"));
        assertTrue(ComicPages.dialogue(page).contains("下雨了"));
    }

    @Test void fallbackNeverSeedsPrimaryCache() throws Exception {
        var db=mock(JdbcTemplate.class);
        var http=mock(org.springframework.web.client.RestTemplate.class);
        var api=new ComicEvidence(http,db,json);
        var first=json.readTree("""
                {"pageNumber":1,"modelVersion":"dual","fallbackReason":"cooldown","workerVersion":"cpu-x"}
                """);
        var second=json.readTree("""
                {"pageNumber":1,"modelVersion":"dual","workerVersion":"gpu-x"}
                """);
        when(http.postForObject(eq(ComicEvidence.BASE+"/page"),any(),eq(JsonNode.class))).thenReturn(first,second);
        for(int i=0;i<2;i++)
            api.page(1,1,"cpu",new byte[]{1},"auto","auto","dual","auto/FAST",null,null);
        var normal=second.path("evidenceKey").asText();
        assertEquals(64,normal.length());
        assertNotEquals(normal,first.path("evidenceKey").asText());
        verify(db,times(2)).queryForList(anyString(),eq(String.class),eq(1L),eq(1),eq("cpu"),eq(normal));
    }

    @Test void rejectInventedPagesAndPenalizeConflicts() {
        assertFalse(ComicNarrative.validAudit(audit(3),pages,"test"));
        assertFalse(ComicNarrative.validAudit(audit(1),pages,"other"));
        assertTrue(ComicNarrative.validAudit(audit(6),pages,"test"));
        var story=json.createObjectNode();
        story.putArray("evidencePages").add(3);
        assertTrue(ComicNarrative.auditPages(pages,story).isEmpty());
        var stats=new ComicNarrative.Stats();
        stats.selected=stats.size=stats.events=2;
        var narrative=new ComicNarrative(null,null,json);
        var unavailable=narrative.grade(story,null,pages,stats,2,0);
        assertTrue(unavailable.path("score").isNull());
        assertTrue(unavailable.path("requiresReview").asBoolean());
        var bad=(com.fasterxml.jackson.databind.node.ObjectNode)audit(6);
        bad.put("facts","contradicted").put("cast","uncertain").put("mixedStories",true);
        var quality=narrative.grade(story,bad,pages,stats,2,0);
        assertTrue(quality.path("requiresReview").asBoolean());
        assertEquals(10,quality.path("score").asInt());
        assertEquals(3,quality.path("warnings").size());
    }

    @Test
    @EnabledIfEnvironmentVariable(named="VISUAL_TEST_JDBC_URL",matches="jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/visual_test.*")
    void correctionReusesUnchangedChaptersAndGuardsAdoption() throws Exception {
        var ds=new DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"),"root",System.getenv("VISUAL_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var db=new JdbcTemplate(ds);
        var prompts=new ComicPromptService(db);
        var queue=new ComicQueue(db,null,prompts);
        var details=new ComicPages(db,queue,json);
        var metadata=new ComicMetadata(db,null,null,null,null,null);
        var ai=mock(ComicEvidence.class);
        var narrative=new ComicNarrative(ai,db,json);
        var caps=json.readTree("""
                {"auditVersion":"audit-1","llm":{"version":"test"}}
                """);
        var cpu=json.readTree("""
                {"evidenceKey":"abc","blocks":[{"id":"t1","text":"噪声","accepted":false,"review":true}]}
                """);
        var stats=new ComicNarrative.Stats();
        stats.size=stats.selected=2;
        var prompt=prompts.active();
        long id=System.currentTimeMillis();
        db.update("INSERT INTO eh_galleries(gid,filename,summary) VALUES(?,'test.cbz','before')",id);
        try {
            assertEquals(1,queue.submit(id,"STANDARD","zh","auto",false,null,2,"mixed"));
            var run=db.queryForObject("SELECT run_id FROM eh_comic_content WHERE gid=?",String.class,id);
            var page=details.prepare(id,1,cpu,false,"rtl");
            assertEquals("",ComicPages.dialogue(page));
            details.save(id,run,1,page,"");
            when(ai.call(anyList(),anyBoolean(),anyString(),anyString(),any(),anyBoolean())).thenAnswer(call->{
                List<Part> input=call.getArgument(0);
                int number=input.get(0).pages().get(0);
                return json.valueToTree(Map.of("summary",input.get(0).text(),"evidencePages",List.of(number),
                        "events",List.of(Map.of("page",number,"action","见面"))));
            });
            when(ai.evaluate(any(),anyList(),any())).thenReturn(audit(6)).thenThrow(new ResourceAccessException("offline"));
            var first=narrative.generate(id,run,pages,prompt,caps,stats,Set.of(),()->{});
            assertEquals(100,first.quality().path("score").asInt());
            db.update("UPDATE eh_comic_content SET status='DRAFT',draft=?,quality=? WHERE gid=?",
                    first.story().toString(),first.quality().toString(),id);
            var edit=new ComicPages.Correction(run,1,Map.of("t1","借书"));
            assertEquals(1,details.correct(id,edit));
            assertThrows(IllegalArgumentException.class,()->details.correct(id,edit));
            assertEquals("噪声",details.detail(id,run,1).at("/blocks/0/text").asText());
            var changed=details.prepare(id,1,cpu,false,"rtl");
            assertTrue(ComicPages.dialogue(changed).contains("借书"));
            ((com.fasterxml.jackson.databind.node.ObjectNode)cpu).put("evidenceKey","different");
            assertEquals("",ComicPages.dialogue(details.prepare(id,1,cpu,false,"rtl")));
            var next=db.queryForObject("SELECT run_id FROM eh_comic_content WHERE gid=?",String.class,id);
            assertNotEquals(run,next);
            assertEquals(1,((List<?>)details.overview(id,next).get("history")).size());
            var result=narrative.generate(id,next,List.of(new Part(List.of(1),"借书"),pages.get(1)),prompt,caps,
                    new ComicNarrative.Stats(),Set.of(),()->{});
            verify(ai,times(3)).call(anyList(),eq(false),anyString(),anyString(),any(),eq(true));
            verify(ai,times(2)).call(anyList(),eq(true),anyString(),anyString(),any(),eq(false));
            assertTrue(result.quality().path("requiresReview").asBoolean());
            db.update("UPDATE eh_comic_content SET status='DRAFT',draft=?,quality=? WHERE gid=?",
                    result.story().toString(),result.quality().toString(),id);
            assertThrows(IllegalArgumentException.class,()->metadata.decide(id,new ComicMetadata.Decision(next,"new",false,false),false));
            assertEquals("before",db.queryForObject("SELECT summary FROM eh_galleries WHERE gid=?",String.class,id));
            metadata.decide(id,new ComicMetadata.Decision(next,"new",false,false,true),false);
            assertThrows(IllegalArgumentException.class,()->details.correct(id,new ComicPages.Correction(next,1,Map.of("t1","edit"))));
        } finally {
            db.update("DELETE FROM eh_comic_chapter WHERE run_id IN (SELECT run_id FROM eh_comic_content WHERE gid=? UNION SELECT run_id FROM eh_comic_analysis_run WHERE gid=?)",id,id);
            for(String table:List.of("eh_comic_page_layout","eh_comic_correction","eh_comic_stage_cache",
                    "eh_comic_analysis_run","eh_comic_content","eh_galleries")) db.update("DELETE FROM "+table+" WHERE gid=?",id);
        }
    }
}
