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
