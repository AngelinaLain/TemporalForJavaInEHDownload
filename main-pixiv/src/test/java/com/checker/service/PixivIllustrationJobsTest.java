package com.checker.service;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.*;
import com.checker.manager.archive.*;
import com.checker.manager.komga.PixivKomgaManager;
import com.checker.service.workflow.PixivIllustrationLookup;
import com.checker.service.workflow.PixivDeepLookup;
import io.temporal.failure.ApplicationFailure;
import io.temporal.client.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PixivIllustrationJobsTest {
    @TempDir Path dir;

    @Test void pathsCannotEscapeMount() throws Exception {
        Path root = Files.createDirectory(dir.resolve("books")).toRealPath();
        Path outside = Files.createFile(dir.resolve("[pixiv-1] outside.epub"));
        assertThrows(Exception.class, () -> PixivIllustrationService.resolve(root, "../" + outside.getFileName()));
        assertThrows(Exception.class, () -> PixivIllustrationService.resolve(root, outside.toString()));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "PIXIV_TEST_JDBC_URL",
            matches = "jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/pixiv_test(\\?.*)?")
    void inspectAndRepairOriginalAndKomgaCopyThenRepeatWithoutDownloads() throws Exception {
        var ds = new DriverManagerDataSource(System.getenv("PIXIV_TEST_JDBC_URL"),"root",System.getenv("PIXIV_TEST_DB_PASSWORD"));
        Flyway.configure().dataSource(ds).load().migrate();
        var jdbc = new JdbcTemplate(ds);
        String name = "[pixiv-904321] book.epub";
        String copy = "Collection/" + name;
        String marker = "[uploadedimage:77]";
        Path source = new PixivEpubPackager().packageBook(List.of(new Novel(904321,"Book","2","Author",
                List.of(),"",null,null,"before "+marker+" after",null)), "Book",null,null);
        Files.createDirectories(dir.resolve("Collection"));
        Files.copy(source,dir.resolve(copy));
        Files.move(source,dir.resolve(name));
        var covers = mock(PixivCoverClient.class);
        var client = mock(WorkflowClient.class);
        var komga = mock(PixivKomgaManager.class);
        var scanner = new PixivIllustrationEpub();
        var lookup = mock(PixivIllustrationLookup.class);
        when(client.newWorkflowStub(eq(PixivIllustrationLookup.class),any(WorkflowOptions.class))).thenReturn(lookup);
        when(lookup.resolve(904321)).thenReturn(List.of(new Illustration(marker,"https://i.pximg.net/77.png")));
        var image = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(16,16,BufferedImage.TYPE_INT_RGB),"png",image);
        when(covers.downloadEmbedded(anyString())).thenReturn(new PixivCoverClient.Cover(image.toByteArray(),"image/png"));
        when(komga.illustrationBook("example","lib")).thenReturn(new PixivKomgaManager.IllustrationBook(
                "example","lib",copy,123,null,null,"READY"));
        var jobs = new PixivIllustrationJobs(jdbc, new PixivIllustrationService(
                jdbc,scanner,client,covers,komga,dir.toString(),"lib"));
        try {
            jdbc.update("INSERT INTO pixiv_novels(novel_id,title,status,archive_path,komga_book_id) VALUES (904321,'Test','IMPORTED',?,'example')",name);
            jdbc.update("INSERT INTO pixiv_collections(id,name) VALUES(904321,'Test')");
            jdbc.update("INSERT INTO pixiv_collection_items(collection_id,novel_id,archive_path,komga_book_id) VALUES (904321,904321,?,'example')",copy);
            var id = jobs.submit(new PixivIllustrationJobs.Request("SELECTED",false,List.of("k:example"),null));
            jobs.drain();
            assertEquals(1,jobs.report(id,1,false).issues());
            verifyNoInteractions(client,komga,covers);
            var fix = jobs.submit(new PixivIllustrationJobs.Request("ISSUES",true,null,id));
            jobs.drain();
            assertEquals(1,jobs.report(fix,1,false).fixed());
            verify(komga).confirmIllustrations(any(),anyLong(),any());
            for (var file : List.of(name,copy))
                assertEquals(0,scanner.inspect(dir.resolve(file),List.of(904321L)).missing());
            try (var files = Files.walk(dir)) {
                assertEquals(2, files.filter(p -> p.toString().endsWith(".bak")).count());
            }
            jobs.submit(new PixivIllustrationJobs.Request("SELECTED",true,List.of("k:example"),null));
            jobs.drain();
            assertEquals("OK",jobs.report(null,1,false).items().get(0).status());
            verify(lookup,times(1)).resolve(904321);

            // Simulate an early export where even the image placeholder was dropped.
            Path lost = new PixivEpubPackager().packageBook(List.of(new Novel(904321,"Book","2","Author",
                    List.of(),"",null,null,"before after",null)), "Book",null,null);
            Files.copy(lost,dir.resolve(copy),StandardCopyOption.REPLACE_EXISTING);
            Files.move(lost,dir.resolve(name),StandardCopyOption.REPLACE_EXISTING);
            var deep = mock(PixivDeepLookup.class);
            when(client.newWorkflowStub(eq(PixivDeepLookup.class),any(WorkflowOptions.class))).thenReturn(deep);
            String digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest("beforeafter".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            var layout = new IllustrationLayout(digest,List.of(new IllustrationAnchor(marker,6,"https://i.pximg.net/77.png")));
            when(deep.compare(eq(904321L),anyString(),anyBoolean(),eq(false)))
                    .thenThrow(ApplicationFailure.newFailure("limit","RateLimitException"))
                    .thenThrow(ApplicationFailure.newFailure("unavailable","NoAvailablePixivAccountException"))
                    .thenReturn(layout);
            var scan = new PixivIllustrationJobs.Request("SELECTED",false,List.of("k:example"),null,true);
            var batch = jobs.submit(scan);
            jobs.drain();
            assertEquals("COOLDOWN",jobs.report(batch,1,false).items().get(0).status());
            jobs.control(batch,"resume");
            jobs.drain();
            assertEquals(0,jobs.report(batch,1,false).done());
            jdbc.update("UPDATE pixiv_illustration_items SET resume_at=NOW(3) WHERE batch_id=?",batch);
            jobs.drain();
            assertTrue(jobs.report(batch,1,false).resumable());
            jobs.control(batch,"resume");
            jobs.drain();
            assertEquals(1,jobs.report(batch,1,false).issues());
            var repaired = jobs.submit(new PixivIllustrationJobs.Request("ISSUES",true,null,batch));
            jobs.drain();
            assertTrue(jobs.report(repaired,1,false).deep());
            assertEquals(1,jobs.report(repaired,1,false).fixed());
            verify(deep,times(1)).compare(904321L,repaired,true,false);
            for (var file : List.of(name,copy))
                assertEquals(new PixivIllustrationEpub.Report(1,0,0),scanner.inspect(dir.resolve(file),List.of(904321L)));
            var stopped = jobs.submit(scan);
            jobs.control(stopped,"stop");
            jobs.drain();
            assertEquals(1,jobs.report(stopped,1,false).cancelled());
        } finally {
            jobs.stop();
            jdbc.update("DELETE FROM pixiv_illustration_items WHERE book_key='k:example'");
            jdbc.update("DELETE FROM pixiv_collection_items WHERE novel_id=904321");
            jdbc.update("DELETE FROM pixiv_collections WHERE id=904321");
            jdbc.update("DELETE FROM pixiv_novels WHERE novel_id=904321");
        }
    }
}
