package com.checker.service.content;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.awt.image.BufferedImage;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ComicPurityTest {
    final ObjectMapper json=new ObjectMapper();

    ObjectNode page(int n,String... values) {
        var page=json.createObjectNode().put("pageNumber",n).put("evidenceKey","verified");
        var blocks=page.putArray("blocks");
        for(String value:values) {
            var b=blocks.addObject().put("accepted",true).put("kind","unframed")
                    .put("id","t"+blocks.size()).put("text",value);
            b.putArray("box").add(.2).add(.01).add(.6).add(.07);
        }
        return page;
    }

    @Test void removeMarginOnFirstPageButKeepBubblesAndOneOffTitles() {
        var filter=new ComicPurity();
        var first=page(1,"每周五更新作品","开往春天的列车","请在终点站下车");
        ((ObjectNode)first.at("/blocks/2")).put("kind","bubble");
        for(var item:List.of(first,page(2,"每周五更新作品","请在终点站下车"),page(3,"每周五更新作品","请在终点站下车"),
                page(4,"请在终点站下车"))) filter.scan(item);
        filter.apply(first,false);
        String words=ComicPages.dialogue(first);
        assertTrue(words.contains("列车") && words.contains("下车"));
        assertFalse(words.contains("更新作品"));
        assertEquals("每周五更新作品",first.at("/blocks/0/text").asText());
        assertEquals("跨页固定边缘文字",first.at("/blocks/0/filterReason").asText());
        assertEquals(1,first.path("filteredBlocks").asInt());
    }

    @Test void mixedPagesAreNotDroppedAndOnlyFilteredRegionsAreMasked() {
        var filter=new ComicPurity();
        var page=page(21,"汉化组宣传","ＷＷＷ．ｅｘａｍｐｌｅ．ｃｏｍ","乘客上了车","我们去旅行吧");
        page.putArray("qrBoxes").addArray().add(.70).add(.75).add(.88).add(.91);
        filter.apply(page,false);
        assertFalse(page.path("nonStory").asBoolean());
        assertEquals(2,page.path("filteredBlocks").asInt());
        assertTrue(ComicPages.dialogue(page).contains("上了车"));
        assertFalse(ComicPages.dialogue(page).contains("宣传"));
        var image=new BufferedImage(100,100,BufferedImage.TYPE_INT_RGB);
        ComicArchive.mask(image,page);
        assertEquals(-1,image.getRGB(30,4));
        assertEquals(-1,image.getRGB(75,80));
        assertNotEquals(-1,image.getRGB(50,50));
        var ad=page(22,"校对招募","汉化组","广告","发布地址");
        filter.apply(ad,false);
        assertTrue(ad.path("nonStory").asBoolean());
        var story=page(23,"淘宝店铺","她想拍摄一部广告片");
        filter.apply(story,false);
        assertFalse(story.path("nonStory").asBoolean());
        assertTrue(ComicPages.dialogue(story).contains("广告片"));
    }

    @Test void promotionalEntitiesStayOutOfVectorsAndIndex() throws Exception {
        var chapter=new ComicV3Test().window(1);
        chapter.put("summary","两人乘车。淘宝店铺宣传。");
        chapter.withArray("links").addObject().put("source","宣传人员").put("target","乘客").put("relation","推广").put("page",1);
        chapter.withArray("facets").addObject().put("kind","setting").put("value","淘宝店铺").put("page",1);
        ComicPurity.cleanOutput(chapter);
        var features=new ComicFeatures(json,json.createObjectNode());
        features.chapter(1,List.of(1),chapter);
        var result=features.finish(json.createArrayNode().add("旅行").add("淘宝店铺"),null);
        assertFalse(result.toString().contains("淘宝"));
        assertFalse(result.toString().contains("宣传"));
        assertEquals("车站",result.at("/featureTexts/setting").asText());
        assertEquals(3,chapter.path("filteredItems").asInt());
        var scene=(ObjectNode)json.readTree("""
                {"scene":"宣传页面","actions":["前往车站","扫码关注"],"characters":["小王"]}
                """);
        ComicPurity.cleanScene(scene);
        assertFalse(scene.has("scene"));
        assertEquals(1,scene.path("actions").size());
    }

    @Test
    @EnabledIfEnvironmentVariable(named="VISUAL_TEST_JDBC_URL",matches="jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/visual_test.*")
    void restoreUnmodifiedTextAndExcludedPage() {
        var ds=new DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"),"root",System.getenv("VISUAL_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var db=new JdbcTemplate(ds);
        var queue=new ComicQueue(db,null,new ComicPromptService(db));
        var details=new ComicPages(db,queue,json);
        long gid=System.currentTimeMillis();
        db.update("INSERT INTO eh_galleries(gid,filename) VALUES(?,'demo.cbz')",gid);
        assertEquals(1,queue.submit(gid,"STANDARD","zh","auto",false,null,3,"mixed"));
        var run=db.queryForObject("SELECT run_id FROM eh_comic_content WHERE gid=?",String.class,gid);
        var cpu=page(7,"招募","新的起点");
        var prev=details.prepare(gid,7,cpu,false,"rtl");
        new ComicPurity().apply(prev,true);
        details.save(gid,run,7,prev,"");
        db.update("UPDATE eh_comic_content SET status='DRAFT' WHERE gid=?",gid);
        assertEquals(1,details.correct(gid,new ComicPages.Correction(run,7,
                Map.of("t1","招募",ComicPurity.PAGE_OVERRIDE,"1"))));
        var next=details.prepare(gid,7,cpu,false,"rtl");
        new ComicPurity().apply(next,true);
        assertFalse(next.path("nonStory").asBoolean());
        assertTrue(ComicPages.dialogue(next).contains("招募"));
        assertTrue(details.detail(gid,run,7).path("nonStory").asBoolean());
    }
}
