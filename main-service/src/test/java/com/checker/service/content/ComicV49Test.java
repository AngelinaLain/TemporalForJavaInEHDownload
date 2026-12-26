package com.checker.service.content;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComicV49Test {
    final ObjectMapper json=new ObjectMapper();

    private ObjectNode opinion(String model,String facts,boolean valid) {
        var out=json.createObjectNode().put("policy","audit-3").put("facts",facts)
                .put("cast","supported").put("modelVersion",model).put("reason","第18页列车进站")
                .put("valid",valid).put("omissions",false).put("noisy",false).put("mixedStories",false).put("sceneOnly",false);
        out.putArray("evidencePages").add(18);
        return out;
    }

    @Test void splitAndRouteExplicitPagesWithoutCrossingStories() {
        var parts=ComicJoint.split("第18页，小林到站，随后在第19页和第20页，小林离开。");
        assertEquals(2,parts.size());
        assertEquals(List.of(18,19,20),ComicJoint.explicit("第18～20页"));
        assertEquals(List.of(18,19,20),ComicJoint.explicit("第18、19、20页"));
        var joint=new ComicJoint(new TreeMap<>(Map.of(16,"小林离开",18,"小林到站",19,"小林离开",20,"离开")),
                new TreeSet<>(Set.of(0,18)),new ComicNarrative.Stats(),null,"",()->{});
        assertEquals(List.of(19,20),ComicJoint.explicit(parts.get(1)));
        assertEquals(List.of(19,20,18),joint.route(19,parts.get(1)));
        assertTrue(joint.route(19,"第16页和第19页").isEmpty());
        assertTrue(joint.route(19,"第21页").isEmpty());
    }

    @Test void rejectMisquotedPageAndRequireAllExplicitPages() throws Exception {
        var req=new ComicJoint.Input(1,18,"statement","第18页和第19页小林出现","旁白：小林到站",
                List.of(new ComicJoint.Nearby(19,"旁白：小林离开")),Map.of());
        var row=(ObjectNode)json.readTree("""
                {"id":1,"page":18,"quote":"小林到站","verdict":"supported",
                 "citations":[{"page":18,"quote":"小林到站","weight":1}]}
                """);
        var item=json.createObjectNode().put("verdict","uncertain");
        ComicJoint.apply(item,req,row);
        assertEquals("uncertain",item.path("verdict").asText());
        row.withArray("citations").addObject().put("page",19).put("quote","小林到站").put("weight",1);
        ComicJoint.apply(item,req,row);
        assertEquals("badCitation",item.path("invalidReason").asText());
        ((ObjectNode)row.at("/citations/1")).put("quote","小林离开");
        var correct=json.createObjectNode();
        ComicJoint.apply(correct,req,row);
        assertEquals("supported",correct.path("verdict").asText());
    }

    @Test void equalVotesAreUncertainAndNoEvidenceHasNoDenominator() {
        var yes=opinion("a","supported",true);
        var no=opinion("b","contradicted",true);
        var invalid=opinion("c","supported",false);
        JsonNode fused=ComicScore49.fuse(List.of(yes,no,invalid));
        assertEquals(2,fused.path("voters").asInt());
        assertEquals("uncertain",fused.path("facts").asText());
        assertTrue(fused.path("disagreement").asBoolean());
        assertEquals("supported",ComicScore49.fuse(List.of(yes,no,invalid.put("valid",true))).path("facts").asText());
        var stats=new ComicNarrative.Stats();
        var q=json.createObjectNode();
        q.set("audit",fused);
        var story=json.createObjectNode().put("summary","小林回家。");
        ComicScore49.assess(story,story.deepCopy(),q,stats,List.of(),"a");
        assertTrue(q.path("score").isNull());
        for(String k:List.of("facts","coverage","sequence","citations","metadata"))
            assertTrue(q.at("/independent/points/"+k).isNull(),k);
        assertTrue(q.at("/independent/search/recall").isNull());
    }

    @Test void baselineComesFromNarrativeNotVisualGuessesAndProductionCanSkipExactQuotes() {
        var pages=List.of(new ComicEvidence.Part(List.of(18),"原文 旁白：小林抵达车站。\n画面 逃离现场"),
                new ComicEvidence.Part(List.of(19),"原文 存疑：小林乘车离开。"));
        var refs=ComicScore49.baseline(pages);
        assertEquals(1,refs.size());
        assertEquals("抵达",refs.get(0).terms().get(0));
        var ai=mock(ComicEvidence.class);
        var stats=new ComicNarrative.Stats();
        var item=json.createObjectNode().put("page",18).put("kind","event").put("claim","小林抵达车站。");
        var joint=new ComicJoint(Map.of(18,"旁白：小林抵达车站。"),new TreeSet<>(Set.of(0)),stats,ai,"judge",()->{});
        joint.verify(List.of(item),x->Map.of());
        assertEquals(1,stats.localChecks);
        assertEquals("supported",item.path("verdict").asText());
        verifyNoInteractions(ai);
        var story=json.createObjectNode().put("detailedSummary","另外一段有充分依据的其他事件。");
        ComicRevision.rebuild(story,List.of(item));
        assertEquals("小林抵达车站。",story.path("summary").asText());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="VISUAL_TEST_JDBC_URL",matches="jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/visual_test.*")
    void queueFreezesModeAndGroupsModels() throws Exception {
        var ds=new org.springframework.jdbc.datasource.DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"),
                "root",System.getenv("VISUAL_TEST_DB_PASSWORD"));
        org.flywaydb.core.Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var tx=new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds);
        var status=tx.getTransaction(null);
        try {
            var db=new JdbcTemplate(ds);
            var ai=mock(ComicEvidence.class);
            when(ai.capabilities()).thenReturn(json.readTree("""
                    {"verify":{"version":"a--cpu:1"},"comparisonVersion":"sample-4","narrativeVersion":"v4.9",
                     "auditVersion":"audit-3","roleCheckVersion":"roles-4"}
                    """));
            when(ai.runtime(null)).thenReturn(json.readTree("""
                    {"story":{"choices":[{"id":"a--cpu"},{"id":"b--gpu"},{"id":"c--gpu"}]}}
                    """));
            var compare=mock(ComicComparison.class);
            when(compare.prepare(any())).thenReturn(new ComicComparison.Sample("fixed",
                    List.of(new ComicEvidence.Part(List.of(3),"小林出发"))));
            var service=new ComicBenchmarks(db,json,compare,ai);
            var targets=List.of(new ComicBenchmarks.Target(1,3),new ComicBenchmarks.Target(2,3));
            var models=List.of("a--cpu","b--gpu");
            var id=service.create(new ComicBenchmarks.Plan("完整",targets,models,null,"full","c--gpu"));
            var batch=service.detail(id);
            assertEquals(3,batch.at("/samples/0/reviewers").size());
            assertEquals("a--cpu",batch.at("/trials/1/model").asText());
            var copy=service.create(new ComicBenchmarks.Plan("日常",null,models,id,"production",null));
            assertEquals("production",service.detail(copy).at("/samples/0/mode").asText());
            assertTrue(service.detail(copy).at("/samples/0/reviewers").isEmpty());
            assertEquals(batch.at("/samples/0/evidence"),service.detail(copy).at("/samples/0/evidence"));
            assertThrows(IllegalArgumentException.class,()->service.create(
                    new ComicBenchmarks.Plan("非法预设",null,models,id,"full","missing")));
            service.close();
        } finally { tx.rollback(status); }
    }

    @Test void completeWorkflowChecksAtomsAndCombinesReviewersWithoutProductionWrites() throws Exception {
        var ai=mock(ComicEvidence.class);
        var db=mock(JdbcTemplate.class);
        var sample=new ComicComparison.Sample("fixed",List.of(new ComicEvidence.Part(List.of(18),"旁白：小林抵达车站。"),
                new ComicEvidence.Part(List.of(19),"旁白：小林离开车站。")));
        var frozen=new ComicBenchmarks.Frozen(1,18,sample,List.of(),List.of("a--cpu","b--gpu","c--gpu"),"full");
        var caps=json.readTree("""
                {"narrativeVersion":"v4.9","roleCheckVersion":"roles-4","auditVersion":"audit-3",
                 "llm":{"version":"base"},"verify":{"version":"a--gpu:1"}}
                """);
        when(ai.request(anyList(),anyBoolean(),anyString(),anyString(),any(),anyBoolean(),eq(true),eq("v4.9"),eq("b--gpu")))
                .thenAnswer(inv->{
                    var story=json.createObjectNode().put("summary","小林抵达车站。").put("modelVersion","b--gpu:1")
                            .put("profileVersion","comic-v3.1").put("narrativeVersion","v4.9");
                    story.putArray("evidencePages").add(18).add(19);
                    if(inv.getArgument(1,Boolean.class))
                        story.put("detailedSummary","第18页，小林抵达车站，随后第19页小林离开车站。");
                    else story.putArray("events").addObject().put("page",18).put("action","小林抵达车站");
                    return story;
                });
        when(ai.joint(anyList())).thenAnswer(inv->{
            var result=json.createObjectNode().put("version","roles-4").put("modelVersion","a--gpu:1");
            List<ComicJoint.Input> inputs=inv.getArgument(0);
            for(var input:inputs) {
                if(input.claim().contains("19")) assertEquals(19,input.page());
                String text=input.page()==18?"小林抵达车站":"小林离开车站";
                result.withArray("checks").addObject().put("id",input.id()).put("page",input.page())
                        .put("quote",text).put("verdict","supported").putArray("citations").addObject()
                        .put("page",input.page()).put("weight",1).put("source","旁白").put("quote",text);
            }
            return result;
        });
        when(ai.auditJoint(any(),anyList(),isNull(),any())).thenReturn(opinion("a--gpu:1","supported",true));
        when(ai.auditJoint(any(),anyList(),eq("b--gpu"),any())).thenReturn(opinion("b--gpu:1","contradicted",true));
        when(ai.auditJoint(any(),anyList(),eq("c--gpu"),any())).thenReturn(opinion("c--gpu:1","supported",true));
        var result=new ComicComparison(db,ai,json).pipeline(
                new ComicComparison.Request(1,18,"b--gpu","fixed","a--gpu:1"),frozen,caps,()->{});
        assertEquals("v4.9",result.path("version").asText());
        assertEquals("supported",result.at("/audit/facts").asText());
        assertEquals(3,result.at("/audit/voters").asInt());
        assertEquals(2,result.at("/metrics/matchedEvents").asInt(),result.at("/metrics").toString());
        assertTrue(result.at("/metrics/search/events").asInt()>0);
        assertTrue(result.at("/metrics/disagreement").asBoolean());
        assertTrue(result.at("/metrics/score").isNumber());
        verifyNoInteractions(db);
    }
}
