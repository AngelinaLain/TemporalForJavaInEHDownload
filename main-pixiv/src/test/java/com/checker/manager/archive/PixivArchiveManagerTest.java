package com.checker.manager.archive;

import com.checker.archive.ArchiveTargetConfig;
import com.checker.manager.komga.PixivKomgaManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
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
}
