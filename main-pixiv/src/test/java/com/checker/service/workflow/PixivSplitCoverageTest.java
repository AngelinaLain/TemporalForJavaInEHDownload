package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivCrawlActivity.*;
import com.checker.manager.archive.PixivArchiveManager.Result;
import com.checker.service.activity.PixivLocalActivity;
import com.checker.service.activity.PixivLocalActivityImpl;
import com.checker.manager.archive.PixivArchiveManager;
import com.checker.manager.novel.PixivNovelManager;
import com.checker.model.dataobject.PixivNovel;
import io.temporal.activity.ActivityOptions;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Workflow;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PixivSplitCoverageTest {
    private static final String OLD = "Author/Series/[pixiv-s99] Series.epub";
    private final PixivLocalActivity local = mock(PixivLocalActivity.class);
    private final PixivCrawlActivity crawl = mock(PixivCrawlActivity.class);

    private String split(int total, long oldId, int version) {
        try (var workflow = mockStatic(Workflow.class)) {
            workflow.when(() -> Workflow.getVersion("pixiv-split-coverage", Workflow.DEFAULT_VERSION, 1))
                    .thenReturn(version);
            workflow.when(() -> Workflow.newActivityStub(eq(PixivCrawlActivity.class), any(ActivityOptions.class)))
                    .thenReturn(crawl);
            workflow.when(() -> Workflow.newActivityStub(eq(PixivLocalActivity.class), any(ActivityOptions.class)))
                    .thenReturn(local);
            when(local.mergedChapters(99)).thenReturn(List.of(new PixivLocalActivity.MergedChapter(oldId, OLD)));
            when(local.mergedSeriesPaths(99)).thenReturn(List.of(OLD));
            when(local.selectAccount()).thenReturn(new PixivLocalActivity.Selection(1, "demo"));
            when(local.maxSeriesChapters()).thenReturn(100);
            when(crawl.fetchSeries(any())).thenReturn(new SeriesResult(99, "Series", total, false, null,
                    List.of(new Chapter(42, 1, "Chapter"))));
            when(crawl.fetchNovel(any())).thenReturn(new Novel(42, "Chapter", "1", "Author", List.of(),
                    "", 99L, 1, "text", null, Map.of()));
            when(local.archiveSplit(anyList(), eq("Series"), isNull()))
                    .thenReturn(List.of(new Result("chapter.epub", "b", null)));
            return new PixivImportWorkflowImpl().importNovel(42, 99L, null, "SPLIT");
        }
    }

    @Test void incompletePageDoesNotTouchExistingBook() {
        assertEquals("IncompleteSeries", assertThrows(ApplicationFailure.class, () -> split(2, 42, 1)).getType());
        verify(local, never()).saveNovel(any(), any());
        verify(local, never()).failed(anyLong(), any());
        verify(local, never()).removeMergedSeries(anyLong(), any());
    }

    @Test void equalCountCannotHideMissingPreviousChapter() {
        assertThrows(ApplicationFailure.class, () -> split(1, 43, 1));
        verify(local, never()).removeMergedSeries(anyLong(), any());
    }

    @Test void unknownCountKeepsOldArchive() {
        assertThrows(ApplicationFailure.class, () -> split(0, 42, 1));
        verify(local, never()).removeMergedSeries(anyLong(), any());
    }

    @Test void completeSplitRemovesOnlyVerifiedPathAfterImport() {
        assertEquals("chapter.epub", split(1, 42, 1));
        var order = inOrder(local);
        order.verify(local).imported(anyList(), eq("chapter.epub"), eq("b"), isNull(), isNull());
        order.verify(local).removeMergedSeries(99, OLD);
        verify(local, times(1)).removeMergedSeries(anyLong(), any());
    }

    @Test void legacyCleanupCannotScanDirectoryOrDeleteReferencedArchives() {
        var manager = mock(PixivNovelManager.class);
        var archive = mock(PixivArchiveManager.class);
        var activity = new PixivLocalActivityImpl(null, manager, archive, null, 100);
        when(manager.mergedChapters(99)).thenReturn(List.of(new PixivNovel())).thenReturn(List.of());
        activity.removeMergedSeries(99, "Author/Series/[pixiv-42] Chapter.epub");
        activity.removeMergedSeries(99, OLD);
        verifyNoInteractions(archive);
        activity.removeMergedSeries(99, OLD);
        verify(archive).removeMergedSeries(99, OLD);
    }

    @Test void oldHistoriesKeepOriginalActivitySequence() {
        split(1, 42, Workflow.DEFAULT_VERSION);
        verify(local, never()).mergedChapters(anyLong());
        verify(local).mergedSeriesPaths(99);
        verify(local).removeMergedSeries(99, "chapter.epub");
    }
}
