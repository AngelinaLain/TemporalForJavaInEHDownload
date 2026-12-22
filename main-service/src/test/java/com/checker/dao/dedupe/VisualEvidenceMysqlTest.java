package com.checker.dao.dedupe;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.checker.model.dataobject.dedupe.AiVisualReviewResultEntity;
import com.checker.model.dataobject.dedupe.GalleryPageEmbeddingEntity;
import com.checker.model.dataobject.dedupe.VisualIndexEntity;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 仅在单独提供的临时本机 MySQL 中验证迁移、并发 upsert 所用唯一键和 JSON 映射。 */
@EnabledIfEnvironmentVariable(named = "VISUAL_TEST_JDBC_URL", matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/visual_test.*")
class VisualEvidenceMysqlTest {
    @Test
    void roundTripsVisualEvidenceAndSeparatesEmbeddingVersions() throws Exception {
        var ds = new DriverManagerDataSource(System.getenv("VISUAL_TEST_JDBC_URL"), "root", System.getenv("VISUAL_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();
        var config = new MybatisConfiguration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(GalleryPageEmbeddingMapper.class);
        config.addMapper(VisualIndexMapper.class);
        config.addMapper(AiVisualReviewResultMapper.class);
        try (var session = new MybatisSqlSessionFactoryBuilder().build(config).openSession()) {
            var mapper = session.getMapper(GalleryPageEmbeddingMapper.class);
            var row = new GalleryPageEmbeddingEntity();
            row.setGid(42L);
            row.setPageIndex(0);
            row.setModelName("dinov2");
            row.setCropType("FULL");
            row.setDimensions(2);
            row.setEmbedding(EmbeddingCodec.encode(new float[]{1, 0}));
            row.setSourceFingerprint("a".repeat(64));
            for (String version : List.of("local", "gpu-dino224-v1:test", "gpu-dino224-v1:test")) {
                row.setModelVersion(version);
                mapper.upsert(row);
            }
            assertEquals(2L, mapper.selectCount(null));
            var indexes = session.getMapper(VisualIndexMapper.class);
            var index = new VisualIndexEntity();
            index.setGid(42L);
            index.setAlgorithmVersion(3);
            index.setBackend("REMOTE_GPU");
            index.setDinoVersion(row.getModelVersion());
            index.setSampleCount(1);
            index.setWarning("等待 CLIP");
            indexes.publish(index);
            assertFalse(indexes.selectById(42L).isComplete());
            index.setClipVersion("gpu-clip512-v1:test");
            index.setLabels("{\"封面\":[1]}");
            index.setWarning(null);
            index.setComplete(true);
            indexes.publish(index);
            session.clearCache();
            assertEquals(1L, indexes.selectCount(null));
            var stored = indexes.selectById(42L);
            assertTrue(stored.isComplete());
            assertNull(stored.getWarning());
            assertEquals(index.getLabels(), stored.getLabels().replace(" ", ""));
            String jobId = UUID.randomUUID().toString();
            try (var sql = session.getConnection().prepareStatement(
                    "INSERT INTO ai_visual_review_jobs(id,left_gid,right_gid,status,analysis_mode) VALUES (?,1,2,'COMPLETED','EMBEDDING_ONLY')")) {
                sql.setString(1, jobId);
                sql.executeUpdate();
            }
            var results = session.getMapper(AiVisualReviewResultMapper.class);
            var result = new AiVisualReviewResultEntity();
            result.setJobId(jobId);
            result.setDecision("SAME_CONTENT");
            result.setConfidence(BigDecimal.ONE);
            result.setVisualEvidence(Map.of("leftLabels", Map.of("封面", List.of(1, 3)), "dinoCached", true));
            results.insert(result);
            session.clearCache();
            assertEquals(result.getVisualEvidence(), results.selectById(result.getId()).getVisualEvidence());
            session.rollback();
        }
    }
}
