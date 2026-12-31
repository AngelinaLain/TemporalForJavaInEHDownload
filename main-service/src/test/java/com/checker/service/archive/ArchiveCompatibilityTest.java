package com.checker.service.archive;

import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.collection.GallerySeriesPlacementService.SeriesPlacement;
import com.checker.shared.Constants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** 验证归档入口各自的历史兼容规则。 */
class ArchiveCompatibilityTest {
    private final SeriesPlacement placement = new SeriesPlacement(7L, "合集", "目录", 2, "签名");

    @Test
    void preservesWritersAndUsesPlacementOnlyForSeries() {
        var gallery = new EhGalleriesEntity();
        gallery.setTags(List.of("artist:甲", "language:chinese", "group:乙"));
        var imported = ComicInfoFactory.forImport(gallery, placement);
        assertEquals(List.of("甲", "乙"), imported.getWriters());
        assertEquals(List.of("language:chinese"), imported.getTags());
        assertEquals("合集", imported.getSeries());
        assertEquals(2, imported.getNumber());
        assertEquals(imported.toXml(), ComicInfoFactory.forSeriesSync(gallery, placement).toXml());
        var repaired = ComicInfoFactory.forRepair(gallery);
        assertEquals(Constants.KOMGA_TARGET_SERIES, repaired.getSeries());
        assertNull(repaired.getNumber());
    }

    @Test
    void toleratesNullTagsOnlyForExistingArchives() {
        var gallery = new EhGalleriesEntity();
        gallery.setTags(Arrays.asList(null, "tag"));
        assertEquals(List.of("tag"), ComicInfoFactory.forSeriesSync(gallery, placement).getTags());
        assertEquals(List.of("tag"), ComicInfoFactory.forRepair(gallery).getTags());
        assertThrows(NullPointerException.class, () -> ComicInfoFactory.forImport(gallery, placement));
    }

    @Test
    void keepsImportAndSeriesValidationSeparate(@TempDir Path dir) throws IOException {
        var archive = dir.resolve("sample.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("page.tiff"));
            zip.write(new byte[]{1, 2, 3});
        }
        var progress = new java.util.concurrent.atomic.AtomicLong();
        ArchiveValidationService.verifyImport(archive, false, progress::set);
        assertEquals(3, progress.get());
        assertThrows(IOException.class, () -> ArchiveValidationService.verifyImport(archive, true, bytes -> {}));
        assertThrows(IOException.class, () -> ArchiveValidationService.verifySeries(archive));
    }
}
