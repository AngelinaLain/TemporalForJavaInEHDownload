package com.checker.service.activity.archive;

import com.checker.config.EhNetworkConfig;
import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.entity.EhGalleriesEntity;
import com.checker.infrastructure.network.EhNetworkClient;
import com.checker.manager.archive.SynologyUploadService;
import com.checker.manager.collection.GallerySeriesPlacementService;
import com.checker.service.content.ComicQueue;
import com.checker.service.rss.RssCollectionService;
import io.temporal.activity.ActivityExecutionContext;
import io.temporal.failure.ApplicationFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.LongConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LocalImportServiceTest {
    /** 第一次上传失败后复用已校验的归档，重试时只替换已变化的简介。 */
    @Test
    void retriesUploadWithoutDownloadingAgain(@TempDir Path root) throws Exception {
        var config = new EhNetworkConfig();
        config.getDownload().setTempDir(root.toString());
        var network = mock(EhNetworkClient.class);
        var galleries = mock(EhGalleriesMapper.class);
        var uploads = mock(SynologyUploadService.class);
        var queue = mock(ComicQueue.class);
        var placement = mock(GallerySeriesPlacementService.class);
        var ctx = mock(ActivityExecutionContext.class);
        var service = new LocalImportService(galleries, uploads, queue, placement, mock(RssCollectionService.class),
                mock(ArchiveVisualIndexService.class), new DownloadCacheService(config, network));
        var gallery = new EhGalleriesEntity();
        gallery.setGid(42L);
        gallery.setTitle("测试");
        gallery.setSummary("首版");
        when(galleries.selectById(42L)).thenReturn(gallery);
        when(placement.resolve(42L)).thenReturn(
                new GallerySeriesPlacementService.SeriesPlacement(1L, "系列", "合集", 3, "签名"));
        when(network.downloadWithResume(eq("source"), any(Path.class), any(LongConsumer.class)))
                .thenAnswer(call -> {
                    Path file = call.getArgument(1);
                    try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
                        zip.putNextEntry(new ZipEntry("001.jpg"));
                        zip.write(new byte[]{1, 2, 3});
                    }
                    return Files.size(file);
                });
        var cbz = root.resolve("gallery-42/final.cbz");
        doThrow(new IOException("模拟上传失败")).doAnswer(call -> {
            try (var zip = new ZipFile(cbz.toFile())) {
                var entry = zip.getEntry("ComicInfo.xml");
                var xml = new String(zip.getInputStream(entry).readAllBytes(), StandardCharsets.UTF_8);
                assertTrue(xml.contains("<Summary>修订</Summary>"));
                assertTrue(xml.contains("<Number>3</Number>"));
                assertNotNull(zip.getEntry("001.jpg"));
            }
            return null;
        }).when(uploads).upload(eq(cbz), eq("合集"), eq("[42] 测试.cbz"), any(LongConsumer.class));

        assertThrows(ApplicationFailure.class, () -> service.run("source", 42L, 1.0, ctx));
        assertTrue(Files.isRegularFile(cbz));
        verifyNoInteractions(queue);

        gallery.setSummary("修订");
        service.run("source", 42L, 1.0, ctx);
        verify(network).downloadWithResume(eq("source"), any(Path.class), any(LongConsumer.class));
        verify(uploads, times(2)).upload(eq(cbz), eq("合集"), eq("[42] 测试.cbz"), any(LongConsumer.class));
        verify(queue).onArchived(42L);
        assertFalse(Files.exists(cbz));
    }
}
