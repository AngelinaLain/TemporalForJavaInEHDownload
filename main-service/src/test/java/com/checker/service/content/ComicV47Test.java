package com.checker.service.content;

import com.fasterxml.jackson.databind.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComicV47Test {
    private final ObjectMapper json=new ObjectMapper();

    @Test void sameWeightsAndReversedActorsCannotGetHighScores() {
        var result=json.createObjectNode().put("version","v4.7").put("modelVersion","foo--cpu:r1").put("judge","foo--gpu:r2");
        var story=result.putObject("story").put("summary","小月帮助小林。").put("plot","小月帮助小林。");
        story.putArray("evidencePages").add(1);
        var audit=result.putObject("audit").put("facts","supported").put("cast","supported");
        var sample=List.of(new ComicEvidence.Part(List.of(1),"小林帮助小月。"));
        ComicComparison.metrics(result,story,sample);
        assertTrue(result.at("/metrics/selfReview").asBoolean());
        assertTrue(result.at("/metrics/score").asInt()<=69);
        audit.putArray("issues").add("roleReversal");
        ComicComparison.metrics(result,story,sample);
        assertEquals(29,result.at("/metrics/score").asInt());
        result.remove("audit");
        ComicComparison.metrics(result,story,sample);
        assertFalse(result.get("metrics").has("score"));
    }

    @Test void cropVectorsRespectBoundariesAndWeakEvidenceStaysOutOfSearch() {
        var frame=json.createObjectNode();
        var actor=frame.putArray("actors").addObject().put("appearance","金色长发黑色外套")
                .put("encoder","dino").put("signature","01".repeat(64));
        var data=actor.putArray("descriptor");
        for(int i=0;i<384;i++) data.add(i==0?1:0);
        var tracks=new ComicClues(new TreeMap<>(Map.of(1,"",2,"",3,"")),Map.of(1,frame,2,frame,3,frame));
        var story=json.createObjectNode();
        tracks.append(story,new TreeSet<>(Set.of(1,3)));
        assertEquals(2,story.at("/visualTracks/0/observations").size());
        assertEquals("DINOv2",story.at("/visualTracks/0/observations/0/feature").asText());
        story.putArray("factChecks").addObject().put("kind","event").put("claim","路人挥手")
                .put("verdict","supported").put("weight",0.45);
        var quality=json.createObjectNode();
        ComicRevision.assess(story,quality,1);
        assertEquals(0,quality.at("/independent/supported").asInt());
    }

    @Test void genericNamesAndOrganizationsAreNotPeople() {
        for(String s:List.of("哈哦","喻喻","力量","女孩子","圣天使","蓝星公司"))
            assertFalse(ComicClues.person(s),s);
        assertEquals("莱皮斯",ComicClues.baseName("圣天使莱皮斯大人"));
        assertFalse(ComicClues.location("艾尔泽姆的新娘"));
        assertTrue(new ComicClues(Map.of(1,"旁白：蓝星公司。"),Map.of()).at(1)
                .stream().anyMatch(m->m.kind().equals("organization")));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="VISUAL_TEST_JDBC_URL",matches="jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/visual_test.*")
    void fixedEvidenceSurvivesSourceChangesAndReview() throws Exception {
        var ds=new DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"),"root",System.getenv("VISUAL_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var tx=new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds);
        var status=tx.getTransaction(null);
        try {
            var db=new JdbcTemplate(ds);
            // Other integration suites leave synthetic queued books. Isolate this queue inside the rollback.
            db.update("UPDATE eh_comic_content SET status='FAILED' WHERE status IN ('QUEUED','STARTING','RUNNING')");
            var ai=mock(ComicEvidence.class);
            when(ai.capabilities()).thenReturn(json.readTree("""
                    {"verify":{"version":"judge"},"comparisonVersion":"sample-2"}
                    """));
            when(ai.runtime(null)).thenReturn(json.readTree("""
                    {"story":{"choices":[{"id":"a--cpu"},{"id":"b--gpu"}]}}
                    """));
            var compare=spy(new ComicComparison(db,ai,json));
            var sample=new ComicComparison.Sample("fixed",List.of(new ComicEvidence.Part(List.of(1),"对白：出发")));
            doReturn(sample).when(compare).prepare(any());
            var modelIds=List.of("a--cpu","b--gpu");
            for(String model:modelIds) when(ai.compare(model,sample.parts())).thenReturn(json.createObjectNode()
                    .put("judge","judge").put("version","v4.7").put("model",model).put("status","ok"));
            var worker=new ComicBenchmarks(db,json,compare,ai);
            var id=worker.create(new ComicBenchmarks.Plan("原始",List.of(new ComicBenchmarks.Target(1,1)),modelIds,null));
            assertTrue(worker.busy());
            assertFalse(worker.list(0).isEmpty());
            worker.next();
            var entry=worker.detail(id).at("/trials/0");
            assertEquals("DONE",entry.path("state").asText(),entry.toString());
            assertTrue(worker.review(id,entry.path("id").asLong(),new ComicBenchmarks.Review(4,"有依据")));
            assertEquals(4,worker.detail(id).at("/trials/0/rating").asInt());
            assertEquals(1,worker.cancel(id));
            var clone=worker.create(new ComicBenchmarks.Plan("复用",null,modelIds,id));
            assertEquals(worker.detail(id).path("samples"),worker.detail(clone).path("samples"));
            worker.next();
            worker.next();
            assertFalse(worker.busy());
            verify(compare,times(1)).prepare(any());
            verify(ai,times(2)).compare("a--cpu",sample.parts());
            worker.close();
        } finally { tx.rollback(status); }
    }
}
