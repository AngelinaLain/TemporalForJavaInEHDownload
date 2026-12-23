package com.checker.service.content;

import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="VISUAL_TEST_JDBC_URL",matches="jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/visual_test.*")
class ComicContentMysqlTest {
    @Test void queueReviewAndRevoke() throws Exception {
        var ds=new DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"),"root",System.getenv("VISUAL_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var db=new JdbcTemplate(ds);
        var prompts=new ComicPromptService(db);
        var queue=new ComicQueue(db,null,prompts);
        var metadata=new ComicMetadata(db,null,null,null,null,null);
        long id=System.currentTimeMillis();
        db.update("INSERT INTO eh_galleries(gid,filename,summary) VALUES(?,'test.cbz','old')",id);
        try {
            assertEquals(1,queue.submit(id,"FAST","auto","rtl",false));
            assertEquals(0,queue.submit(id,"FAST","auto","rtl",false));
            String run=db.queryForObject("SELECT run_id FROM eh_comic_content WHERE gid=?",String.class,id);
            var choice=new ComicMetadata.Decision(run,"new",false,true);
            db.update("UPDATE eh_comic_content SET status='DRAFT' WHERE gid=?",id);
            metadata.decide(id,choice,false);
            assertEquals("new",db.queryForObject("SELECT summary FROM eh_galleries WHERE gid=?",String.class,id));
            assertThrows(IllegalArgumentException.class,()->metadata.decide(id,choice,true));
            db.update("UPDATE eh_comic_content SET komga_status='DONE' WHERE gid=?",id);
            db.update("UPDATE eh_galleries SET summary='edited' WHERE gid=?",id);
            assertThrows(IllegalArgumentException.class,()->metadata.decide(id,choice,true));
            db.update("UPDATE eh_galleries SET summary='new' WHERE gid=?",id);
            metadata.decide(id,choice,true);
            assertEquals("old",db.queryForObject("SELECT summary FROM eh_galleries WHERE gid=?",String.class,id));
            assertEquals("PENDING",db.queryForObject("SELECT komga_status FROM eh_comic_content WHERE gid=?",String.class,id));
            db.update("UPDATE eh_comic_content SET komga_status='DONE' WHERE gid=?",id);
            db.update("UPDATE eh_galleries SET summary='edited' WHERE gid=?",id);
            assertEquals(1,queue.submit(id,"STANDARD","en","ltr",true));
            assertEquals("edited",db.queryForObject("SELECT original_summary FROM eh_comic_content WHERE gid=?",String.class,id));
            assertThrows(IllegalArgumentException.class,()->metadata.decide(id,choice,false));

            var http=new RestTemplate();
            var server=MockRestServiceServer.bindTo(http).build();
            var evidence=new ComicEvidence(http,db,new ObjectMapper());
            byte[] image={1,2,3};
            server.expect(requestTo(ComicEvidence.BASE+"/page")).andRespond(withSuccess(
                    "{\"pageNumber\":1,\"modelVersion\":\"v1\",\"blocks\":[]}",MediaType.APPLICATION_JSON));
            server.expect(requestTo(ComicEvidence.BASE+"/page")).andRespond(withServerError());
            var result=evidence.page(id,1,"ocr",image,"en","ltr","v1","",null,null);
            assertThrows(org.springframework.web.client.RestClientException.class,
                    ()->evidence.page(id,2,"ocr",image,"en","ltr","v1","",null,null));
            server.verify();
            server.reset();
            assertEquals(result,evidence.page(id,1,"ocr",image,"en","ltr","v1","",null,null));
            server.expect(requestTo(ComicEvidence.BASE+"/page")).andRespond(withSuccess(
                    "{\"pageNumber\":1,\"modelVersion\":\"v2\"}",MediaType.APPLICATION_JSON));
            server.expect(requestTo(ComicEvidence.BASE+"/summary")).andRespond(withSuccess(
                    "{\"summary\":\"invalid\",\"evidencePages\":[9]}",MediaType.APPLICATION_JSON));
            assertEquals("v2",evidence.page(id,1,"ocr",image,"en","ltr","v2","",null,null).path("modelVersion").asText());
            assertThrows(IllegalArgumentException.class,()->evidence.summarize(
                    List.of(new ComicEvidence.Part(List.of(1),"test")),"1","分段","最终",()->{}));
            server.verify();
        } finally {
            db.update("DELETE FROM eh_comic_page_cache WHERE gid=?",id);
            db.update("DELETE FROM eh_comic_content WHERE gid=?",id);
            db.update("DELETE FROM eh_galleries WHERE gid=?",id);
        }
    }

    @Test void promptVersionsAndCacheIsolation() throws Exception {
        var ds=new DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"),"root",System.getenv("VISUAL_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var db=new JdbcTemplate(ds);
        var prompts=new ComicPromptService(db);
        int original=prompts.active().version();
        String note="junit-prompt-"+System.nanoTime();
        long id=2_000_000_000L+(System.nanoTime()%1_000_000_000L);
        try {
            var created=prompts.create(new ComicPromptService.PromptRequest(
                    "vision-v","layout-v","segment-v","final-v",note,false));
            assertFalse(created.active());
            assertEquals(original,prompts.active().version());
            assertEquals("vision-v",prompts.require(created.version()).vision());

            var selected=prompts.activate(created.version());
            assertTrue(selected.active());
            assertEquals(created.version(),prompts.active().version());
            var overview=prompts.overview();
            assertEquals(created.version(),overview.active());
            assertTrue(overview.versions().stream().anyMatch(v->v.version()==created.version() && v.active()));
            assertEquals(ComicPromptService.defaults(),overview.defaults());

            db.update("INSERT INTO eh_galleries(gid,filename) VALUES(?,'prompt-cache-test.cbz')",id);
            var http=new RestTemplate();
            var server=MockRestServiceServer.bindTo(http).build();
            var evidence=new ComicEvidence(http,db,new ObjectMapper());
            byte[] image={1,2,3};

            server.expect(requestTo(ComicEvidence.BASE+"/page")).andRespond(withSuccess(
                    "{\"pageNumber\":1,\"modelVersion\":\"v1\",\"scene\":\"first\"}",MediaType.APPLICATION_JSON));
            assertEquals("first",evidence.page(id,1,"vision",image,"en","ltr","v1","ocr evidence",
                    created.version(),"prompt A").path("scene").asText());
            server.verify();
            server.reset();

            server.expect(requestTo(ComicEvidence.BASE+"/page")).andRespond(withSuccess(
                    "{\"pageNumber\":1,\"modelVersion\":\"v1\",\"scene\":\"second\"}",MediaType.APPLICATION_JSON));
            assertEquals("second",evidence.page(id,1,"vision",image,"en","ltr","v1","ocr evidence",
                    created.version(),"prompt B").path("scene").asText());
            server.verify();
            server.reset();

            // 相同提示词可复用缓存；缓存不应把 B 的结果误当成 A。
            assertEquals("second",evidence.page(id,1,"vision",image,"en","ltr","v1","ocr evidence",
                    created.version(),"prompt B").path("scene").asText());
            server.verify();
            server.reset();

            server.expect(requestTo(ComicEvidence.BASE+"/page")).andRespond(withSuccess(
                    "{\"pageNumber\":1,\"modelVersion\":\"v1\",\"scene\":\"third\"}",MediaType.APPLICATION_JSON));
            assertEquals("third",evidence.page(id,1,"vision",image,"en","ltr","v1","ocr evidence",
                    created.version(),"prompt A").path("scene").asText());
            server.verify();
        } finally {
            prompts.activate(original);
            db.update("DELETE FROM eh_comic_page_cache WHERE gid=?",id);
            db.update("DELETE FROM eh_galleries WHERE gid=?",id);
            db.update("DELETE FROM eh_comic_prompt_versions WHERE note=?",note);
        }
    }
}
