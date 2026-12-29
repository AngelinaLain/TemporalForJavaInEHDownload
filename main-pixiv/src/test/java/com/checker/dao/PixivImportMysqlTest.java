package com.checker.dao;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.checker.manager.novel.PixivNovelManager;
import com.checker.model.dataobject.PixivNovel;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import java.util.List;
import com.checker.common.temporal.pixiv.PixivCrawlActivity.*;
import com.checker.service.PixivNovelLinks;
import com.checker.service.PixivShelfService;
import com.checker.service.PixivIllustrationJobs;
import com.checker.service.PixivIllustrationService;
import com.checker.service.PixivShelfService.*;

import static org.junit.jupiter.api.Assertions.*;

/** Only an explicit, disposable local database is eligible. Each test rolls back its rows. */
@EnabledIfEnvironmentVariable(named = "PIXIV_TEST_JDBC_URL",
        matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/pixiv_test(\\?.*)?")
class PixivImportMysqlTest {
    private SqlSession session;

    @BeforeEach void open() {
        var ds = new DriverManagerDataSource(System.getenv("PIXIV_TEST_JDBC_URL"),
                "root", System.getenv("PIXIV_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).load().migrate();
        var config = new MybatisConfiguration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(PixivSubscriptionItemMapper.class);
        config.addMapper(PixivSubscriptionMapper.class);
        config.addMapper(PixivNovelMapper.class);
        session = new MybatisSqlSessionFactoryBuilder().build(config).openSession(false);
    }

    @AfterEach void close() {
        if (session != null) {
            session.rollback(true);
            session.close();
        }
    }

    @Test void retryRequestIsIndependentOfMetadataAndClearedOnSuccess() {
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(
                new org.springframework.jdbc.datasource.SingleConnectionDataSource(session.getConnection(), true));
        var library = new PixivNovelManager(jdbc, session.getMapper(PixivNovelMapper.class),
                new com.fasterxml.jackson.databind.ObjectMapper(), session.getMapper(PixivSubscriptionItemMapper.class));
        var novel = new Novel(42, "Title", "7", "author", List.of(), "", 99L, 1, "body", null);
        library.save(novel, "Series");
        library.recordImportFailure(42, null, 7L, "SINGLE", "failed");
        var single = library.list(10).get(0);
        assertEquals(99L, single.getSeriesId());
        assertEquals("SINGLE", single.getRetryMode());
        assertNull(single.getRetrySeriesId());
        assertEquals(7L, single.getRetryCollectionId());

        library.seriesProgress(42, 99, "Series", false);
        library.recordImportFailure(42, 99L, 8L, "SPLIT", "failed");
        var split = library.get(42);
        assertEquals("FAILED", split.getStatus());
        assertEquals("SPLIT", split.getRetryMode());
        assertEquals(99L, split.getRetrySeriesId());
        assertEquals(8L, split.getRetryCollectionId());

        library.imported(List.of(novel), "old.epub", "book");
        library.seriesProgress(42, 99, "Series", false);
        library.recordImportFailure(42, 99L, null, "MERGED", "failed");
        session.clearCache();
        var saved = library.get(42);
        assertEquals("IMPORTED", saved.getStatus());
        assertNull(saved.getRetryMode());
        assertNull(saved.getRetrySeriesId());
        assertNull(saved.getRetryCollectionId());
    }

    @Test void illustrationQueueDeduplicatesBooksAndTargetsOnlyMissing() {
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(
                new org.springframework.jdbc.datasource.SingleConnectionDataSource(session.getConnection(), true));
        jdbc.update("INSERT INTO pixiv_novels(novel_id,title,status,komga_book_id) VALUES " +
                "(1,'first','IMPORTED','a'),(2,'second','IMPORTED','a'),(3,'third','IMPORTED','b'),(4,'fourth','FAILED','c')");
        var jobs = new PixivIllustrationJobs(jdbc, org.mockito.Mockito.mock(PixivIllustrationService.class));
        var check = new PixivIllustrationJobs.Request("ALL",false,null,null);
        var id = jobs.submit(check);
        assertEquals(2,jobs.report(id,1,false).total());
        assertThrows(IllegalStateException.class, () -> jobs.submit(check));
        jdbc.update("UPDATE pixiv_illustration_items SET status=IF(book_key='k:a','MISSING','OK') WHERE batch_id=?",id);
        assertEquals(1,jobs.report(null,1,true).items().size());
        var follow = jobs.submit(new PixivIllustrationJobs.Request("ISSUES",true,null,id));
        var result = jobs.report(follow,1,false);
        assertTrue(result.repair());
        assertEquals(1,result.total());
        assertEquals("k:a",result.items().get(0).key());
    }

    @Test void shelfUsesOneChapterForAllTagsAndPagesBooksBeforeExpanding() throws Exception {
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(
                new org.springframework.jdbc.datasource.SingleConnectionDataSource(session.getConnection(), true));
        var library = new PixivNovelManager(jdbc, session.getMapper(PixivNovelMapper.class),
                new com.fasterxml.jackson.databind.ObjectMapper(), session.getMapper(PixivSubscriptionItemMapper.class));
        var shelf = new PixivShelfService(jdbc, new PixivNovelLinks("https://example.org", ""),
                org.mockito.Mockito.mock(com.checker.manager.collection.PixivCollectionManager.class));
        for (int i = 1; i <= 3; i++) {
            var tags = i == 1 ? List.of("日常", "猫") : i == 2 ? List.of("旅行") : List.of("旅館");
            library.save(new Novel(i, "title", "7", "author", tags, "caption", 51L, i, "body", null), "Series");
            jdbc.update("UPDATE pixiv_novels SET status='IMPORTED',komga_book_id=? WHERE novel_id=?", i<3?"a":"b",i);
        }
        shelf.update(new PixivShelfService.Tag("猫",null,"cat",true,false,0));
        assertEquals(1,shelf.tags("cat","","favorite",1,20).size());
        assertEquals("日常",shelf.tags("","猫","",1,20).get(0).name());
        var a = new SearchOptions(false,List.of(),null,null,null,"series");
        var b = new SearchOptions(true,List.of(),null,null,null,"series");
        var tags = List.of("cat","旅行");
        assertEquals(0,shelf.find(new Query(1,1,"","","",null,tags,a,false,"")).total());
        var book = shelf.find(new Query(1,1,"","","",null,tags,b,false,"")).books().get(0);
        assertEquals(2,book.chapters().size());
        assertEquals("https://example.org/book/a",book.chapters().get(0).getKomgaUrl());
        var page = shelf.find(new Query(2,1,"Series","","",null,null,null,false,"bookmarks"));
        assertEquals(2,page.total());
        assertEquals(1,page.books().size());
        shelf.update(new PixivShelfService.Tag("旅行",null,null,false,true,0));
        assertEquals(0,shelf.find(new Query(1,1,"","","",null,List.of("cat"),a,false,"")).total());
    }

    @Test void refreshPreservesBookAndNonEmptyTagsAndReindexesTranslations() {
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(
                new org.springframework.jdbc.datasource.SingleConnectionDataSource(session.getConnection(), true));
        var library = new PixivNovelManager(jdbc, session.getMapper(PixivNovelMapper.class),
                new com.fasterxml.jackson.databind.ObjectMapper(), session.getMapper(PixivSubscriptionItemMapper.class));
        var shelf = new PixivShelfService(jdbc, new PixivNovelLinks("https://example.org", ""),
                org.mockito.Mockito.mock(com.checker.manager.collection.PixivCollectionManager.class));
        jdbc.update("INSERT INTO pixiv_novels(novel_id,title,status,komga_book_id,text_length) " +
                "VALUES(8,'first','IMPORTED','book',90)");
        var info = new Details(java.util.Map.of("猫","cat"),100,7,99,null,null,null,null);
        for (List<String> labels : List.of(List.of("猫"),List.<String>of())) {
            library.refreshMetadata(new Novel(8,"changed","1","name",labels,null,null,null,null,null,null,info));
        }
        var opts = new SearchOptions(false,List.of(),90,90,7,null);
        var result = shelf.find(new Query(1,1,"","","",null,List.of("cat"),opts,false,"bookmarks"));
        assertEquals(1,result.total());
        var row = result.books().get(0).chapters().get(0);
        assertEquals("first",row.getTitle());
        assertEquals("book",row.getKomgaBookId());
        assertTrue(row.getMatched());
        assertTrue(row.getTags().contains("猫"));
    }

    @Test void searchQueueExcludesBaselineAndReclaimsFailuresOnlyOnce() throws Exception {
        try (var sql = session.getConnection().createStatement()) {
            sql.executeUpdate("INSERT INTO pixiv_subscriptions(id,name,tags) VALUES(7,'Search','[]')");
        }
        var items = session.getMapper(PixivSubscriptionItemMapper.class);
        items.insertIfAbsent(7, 41, 99L, "Baseline");
        items.enqueue(7, 42, 99L, "New");
        assertEquals(0, items.enqueue(7, 42, 99L, "Repeated"));
        assertEquals(List.of(42L), items.pendingSearch(7, false));
        assertEquals(2, items.pendingSearch(7, true).size());
        assertEquals(0, items.statusBySeries(99, "IMPORTING"));
        assertEquals(1, items.claimImport(7, 42));
        assertEquals(0, items.claimImport(7, 42));
        assertTrue(items.pendingSearch(7, false).isEmpty());
        items.launchFailed(7, 42);
        assertEquals(List.of(42L), items.pendingSearch(7, false));
        items.claimImport(7, 42);
        items.statusByNovel(42, "IMPORTED");
        assertEquals(0, items.launchFailed(7, 42));
        assertTrue(items.pendingSearch(7, false).isEmpty());
    }

    @Test void nullCollectionIsPersisted() throws Exception {
        try (var sql = session.getConnection().createStatement()) {
            sql.executeUpdate("INSERT INTO pixiv_collections(id,name) VALUES(7,'Old')");
            sql.executeUpdate("INSERT INTO pixiv_subscriptions(id,name,tags,collection_id) VALUES(7,'Search','[]',7)");
        }
        var mapper = session.getMapper(PixivSubscriptionMapper.class);
        var sub = mapper.selectById(7L);
        assertEquals(7L, sub.getCollectionId());
        sub.setCollectionId(null);
        mapper.updateById(sub);
        assertNull(mapper.selectById(7L).getCollectionId());
    }

    @Test void snapshotMatchesExactSeriesAndOnlyMergedFilenames() throws Exception {
        try (var sql = session.getConnection().createStatement()) {
            sql.executeUpdate("INSERT INTO pixiv_novels(novel_id,series_id,title,archive_path) VALUES " +
                    "(42,99,'A','dir/[pixiv-s99] A.epub'),(43,99,'B','dir/[pixiv-s99] A.epub')," +
                    "(44,99,'C','[pixiv-s99]/[pixiv-44] C.epub'),(45,99,'D','dir/[pixiv-s999] D.epub')");
        }
        var novels = new PixivNovelManager(null, session.getMapper(PixivNovelMapper.class), null, null);
        assertEquals(List.of(42L, 43L), novels.mergedChapters(99).stream().map(PixivNovel::getNovelId).toList());
    }
}
