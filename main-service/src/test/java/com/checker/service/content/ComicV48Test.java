package com.checker.service.content;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComicV48Test {
    private final ObjectMapper json=new ObjectMapper();

    private ObjectNode audit(String model,boolean valid) {
        var row=json.createObjectNode().put("modelVersion",model).put("facts","supported")
                .put("cast","supported").put("reason",valid?"第 3 页列车到站":"不适宜")
                .put("omissions",false).put("mixedStories",false).put("sceneOnly",false).put("noisy",false)
                .put("policy","audit-2").put("valid",valid);
        row.putArray("evidencePages").add(3);
        if(!valid) row.putArray("invalidReasons").add("offTask");
        return row;
    }

    @Test void frozenPipelineChecksFactsButNeverSendsAnswersOrWritesProductionRows() throws Exception {
        var ai=mock(ComicEvidence.class);
        var db=mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var sample=new ComicComparison.Sample("abc",List.of(new ComicEvidence.Part(List.of(3),
                "对白：小林君，列车到站了。\n旁白：小林在车站等小陈。\n画面：似乎在战斗。")));
        var refs=List.of(new ComicBenchmarks.Reference(3,List.of("列车","到站")),
                new ComicBenchmarks.Reference(3,List.of("不发送给模型")));
        var frozen=new ComicBenchmarks.Frozen(1,3,sample,refs,List.of("a--gpu","b--gpu"));
        var caps=json.readTree("""
                {"narrativeVersion":"v4.8","auditVersion":"audit-2","roleCheckVersion":"roles-3",
                "llm":{"version":"base"},"verify":{"version":"a--gpu:1"}}
                """);
        when(ai.request(anyList(),anyBoolean(),anyString(),anyString(),any(),anyBoolean(),eq(true),
                eq("v4.8"),eq("b--gpu"))).thenAnswer(inv->{
            assertFalse(inv.getArgument(0).toString().contains("不发送给模型"));
            var story=json.createObjectNode().put("summary","列车到站。").put("modelVersion","b--gpu:1")
                    .put("profileVersion","comic-v3.1").put("narrativeVersion","v4.8");
            story.putArray("evidencePages").add(3);
            story.putArray("rawAttempts").addObject().put("content","模型原始数据");
            if(inv.getArgument(1,Boolean.class)) {
                story.put("detailedSummary","小林在车站等小陈。").put("endingType","开放结局");
                story.putArray("characters").add("角色A").add("小林");
                story.putArray("locations").add("战斗场景");
            } else {
                story.putArray("events").addObject().put("action","列车到站").put("page",3);
                story.putArray("facets").addObject().put("kind","keyword").put("page",3).put("value","列车");
                story.withArray("facets").addObject().put("kind","keyword").put("page",3).put("value","战斗");
            }
            return story;
        });
        when(ai.checkLayers(anyList())).thenAnswer(inv->{
            JsonNode items=json.valueToTree(inv.getArgument(0,Object.class));
            var result=json.createObjectNode().put("version","roles-3").put("modelVersion","a--gpu:1");
            for(var i:items) result.withArray("checks").addObject().put("id",i.path("id").asInt())
                    .put("page",3).put("verdict","supported").put("weight",1)
                    .put("quote",i.path("claim").asText().contains("小林")?"小林在车站等小陈":"列车到站");
            return result;
        });
        when(ai.auditLayers(any(),anyList(),isNull(),any())).thenReturn(audit("a--gpu:1",false));
        when(ai.auditLayers(any(),anyList(),eq("b--gpu"),any())).thenReturn(audit("b--gpu:1",true));
        var service=new ComicComparison(db,ai,json);
        var req=new ComicComparison.Request(1,3,"b--gpu","abc","a--gpu:1");
        var result=service.pipeline(req,frozen,caps,()->{});
        assertEquals(2,result.path("rawAttempts").size());
        assertTrue(ComicAssessment.contains(result.at("/story/searchMetadata/terms"),"列车"));
        assertFalse(ComicAssessment.contains(result.at("/story/searchMetadata/terms"),"战斗"));
        assertEquals(2,result.at("/quality/reviews").size());
        assertTrue(result.at("/metrics/selfReview").asBoolean());
        assertEquals(1,result.at("/metrics/invalidReviews").asInt());
        assertTrue(result.at("/metrics/score").asInt(101)<=69);
        assertEquals(1,result.at("/metrics/matchedEvents").asInt());
        assertEquals(10,result.at("/metrics/points/coverage").asInt());
        assertTrue(result.at("/story/searchMetadata/locations").isEmpty());
        assertFalse(result.at("/story/searchMetadata").toString().contains("角色A"));
        assertTrue(result.at("/story/endingType").asText().isEmpty());
        when(ai.auditLayers(any(),anyList(),eq("b--gpu"),any())).thenReturn(audit("b--gpu:1",false));
        var allInvalid=service.pipeline(req,frozen,caps,()->{});
        assertTrue(allInvalid.at("/metrics/score").isNull());
        assertTrue(allInvalid.at("/quality/score").isNull());
        verifyNoInteractions(db);
    }

    @Test void anticipatedOutcomesAreNotEstablishedEvents() {
        assertTrue(ComicLedger.futureMismatch("小林已经成为了队长","明天你会成为队长"));
        assertFalse(ComicLedger.futureMismatch("小林将成为队长","明天你会成为队长"));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="VISUAL_TEST_JDBC_URL",matches="jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/visual_test.*")
    void snapshotStoresPageAnnotationsAndSurvivesEdits() throws Exception {
        var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"),
                "root",System.getenv("VISUAL_TEST_DB_PASSWORD"));
        org.flywaydb.core.Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var tx=new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds);
        var status=tx.getTransaction(null);
        try {
            var db=new org.springframework.jdbc.core.JdbcTemplate(ds);
            var ai=mock(ComicEvidence.class);
            when(ai.capabilities()).thenReturn(json.readTree("""
                    {"verify":{"version":"judge:1"},"comparisonVersion":"sample-3"}
                    """));
            when(ai.runtime(null)).thenReturn(json.readTree("""
                    {"story":{"choices":[{"id":"a--cpu"},{"id":"b--gpu"}]}}
                    """));
            var worker=new ComicBenchmarks(db,json,new ComicComparison(db,ai,json),ai);
            long gid=System.nanoTime();
            String run=UUID.randomUUID().toString();
            db.update("""
                    INSERT INTO eh_comic_content(gid,run_id,mode,lang,direction,status,prompt_version)
                    VALUES(?,?,'DEEP','zh','rtl','DRAFT','1')
                    """,gid,run);
            db.update("""
                    INSERT INTO eh_comic_v4_evidence(run_id,gid,page_no,role_json,dialogue,scene,included)
                    VALUES(?,?,3,'{}','旁白：小林到车站。','{"scene":"列车进站"}',1)
                    """,run,gid);
            var target=new ComicBenchmarks.Target(gid,2,List.of(new ComicBenchmarks.Reference(3,List.of("小林","车站"))));
            var models=List.of("a--cpu","b--gpu");
            var id=worker.create(new ComicBenchmarks.Plan("固定",List.of(target),models,null));
            var before=worker.detail(id).path("samples");
            assertEquals("列车进站",before.at("/0/evidence/observations/3/scene/scene").asText());
            assertEquals("车站",before.at("/0/references/0/terms/1").asText());
            db.update("UPDATE eh_comic_v4_evidence SET dialogue='已变更' WHERE run_id=?",run);
            var copy=worker.create(new ComicBenchmarks.Plan("复用",null,models,id));
            assertEquals(before,worker.detail(copy).path("samples"));
            var invalid=new ComicBenchmarks.Target(gid,2,List.of(new ComicBenchmarks.Reference(4,List.of("未知"))));
            assertThrows(IllegalArgumentException.class,()->worker.create(
                    new ComicBenchmarks.Plan("拒绝越页标注",List.of(invalid),models,null)));
            worker.close();
        } finally { tx.rollback(status); }
    }

    @Test void pageNumbersAloneAreWorthNothingAndIndependentReviewWins() {
        var ai=mock(ComicEvidence.class);
        var story=json.createObjectNode().put("modelVersion","a--gpu:1").put("summary","列车到站。");
        story.putArray("evidencePages").add(3);
        var pages=List.of(new ComicEvidence.Part(List.of(3),"山上没有车站"));
        var stats=new ComicNarrative.Stats();
        stats.reviewers=List.of("a--gpu","b--cpu");
        when(ai.auditLayers(any(),anyList(),isNull(),any())).thenReturn(audit("a--gpu:1",true));
        when(ai.auditLayers(any(),anyList(),eq("b--cpu"),any())).thenReturn(audit("b--cpu:1",true).put("facts","contradicted"));
        var q=json.createObjectNode();
        q.set("audit",ComicAssessment.review(ai,story,pages,"a--gpu:1",stats,()->{}));
        assertEquals("b--cpu:1",q.at("/audit/modelVersion").asText());
        q.putObject("independent");
        ComicAssessment.assess(story,story.deepCopy(),q,stats,pages,"a--gpu:1");
        assertTrue(q.at("/independent/disagreement").asBoolean());
        assertEquals(0,q.at("/independent/points/citations").asInt(-1));
        assertTrue(q.path("score").asInt(101)<=39);
    }
}
