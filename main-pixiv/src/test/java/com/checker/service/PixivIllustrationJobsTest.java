package com.checker.service;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.*;
import com.checker.manager.archive.*;
import com.checker.manager.komga.PixivKomgaManager;
import com.checker.service.workflow.PixivIllustrationLookup;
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
        } finally {
            jobs.stop();
            jdbc.update("DELETE FROM pixiv_illustration_items WHERE book_key='k:example'");
            jdbc.update("DELETE FROM pixiv_collection_items WHERE novel_id=904321");
            jdbc.update("DELETE FROM pixiv_collections WHERE id=904321");
            jdbc.update("DELETE FROM pixiv_novels WHERE novel_id=904321");
        }
    }
}
