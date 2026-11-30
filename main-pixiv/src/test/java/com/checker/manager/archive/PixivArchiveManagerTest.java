package com.checker.manager.archive;

import com.checker.archive.ArchiveTargetConfig;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.manager.komga.PixivKomgaManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PixivArchiveManagerTest {
    @TempDir Path mount;

    @Test
    void removesOnlyOldCombinedBookAfterSplitBooksExist() throws Exception {
        PixivKomgaManager komga = mock(PixivKomgaManager.class);
        PixivArchiveManager archive = new PixivArchiveManager(mount.toString(), "", "library", "", "", "", "", "",
                "", 22, "", "", "", "BY_AUTHOR_OR_SERIES",
                mock(PixivEpubPackager.class), mock(PixivCoverClient.class), komga);
        Path series = Files.createDirectories(mount.resolve("Author/Series"));
        Path combined = Files.writeString(series.resolve("[pixiv-s99] Series.epub"), "old");
        Path chapter = Files.writeString(series.resolve("[pixiv-42] Chapter.epub"), "new");
        archive.removeMergedSeries(99, "Author/Series/[pixiv-42] Chapter.epub");
        assertFalse(Files.exists(combined));
        assertTrue(Files.exists(chapter));
        verify(komga).scanAndConfirmRemoved(any(ArchiveTargetConfig.class), eq("Author/Series"),
                eq("[pixiv-s99] Series.epub"), eq("[pixiv-s99]"));
    }

    @Test
    void writesAllChaptersBeforeOneKomgaScan() throws Exception {
        PixivKomgaManager komga = mock(PixivKomgaManager.class);
        PixivCoverClient covers = mock(PixivCoverClient.class);
        when(covers.download(anyString())).thenReturn(new PixivCoverClient.Cover(null, null));
        PixivArchiveManager archive = new PixivArchiveManager(mount.toString(), "", "library", "", "", "", "", "",
                "", 22, "", "", "", "BY_AUTHOR_OR_SERIES", new PixivEpubPackager(), covers, komga);
        when(komga.scanAndConfirmBatch(any(), anyList(), eq("Collection"))).thenAnswer(call -> {
            List<PixivKomgaManager.BatchBook> books = call.getArgument(1);
            assertEquals(2, books.size());
            for (PixivKomgaManager.BatchBook book : books)
                assertTrue(Files.exists(mount.resolve(book.relativeDir()).resolve(book.filename())));
            return List.of(new PixivKomgaManager.ScanResult("book-1", "collection-1"),
                    new PixivKomgaManager.ScanResult("book-2", "collection-1"));
        });
        List<PixivCrawlActivity.Novel> chapters = List.of(
                new PixivCrawlActivity.Novel(42, "First", "1", "Author", List.of("tag"), "Summary", 99L, 1, "Text", "cover"),
                new PixivCrawlActivity.Novel(43, "Second", "1", "Author", List.of("tag"), "", 99L, 2, "Text", "cover"));
        List<PixivArchiveManager.Result> result = archive.archiveSplit(chapters, "Series", "Collection");
        assertEquals(2, result.size());
        assertNotEquals(result.get(0).bookId(), result.get(1).bookId());
        verify(komga, times(1)).scanAndConfirmBatch(any(), anyList(), eq("Collection"));
    }
}
