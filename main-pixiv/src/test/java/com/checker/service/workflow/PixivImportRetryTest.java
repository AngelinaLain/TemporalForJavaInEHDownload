package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivCrawlActivity.*;
import com.checker.common.temporal.pixiv.PixivTasks;
import com.checker.service.activity.PixivLocalActivity;
import com.checker.service.activity.PixivSeriesActivity;
import io.temporal.client.WorkflowFailedException;
import io.temporal.client.WorkflowOptions;
import io.temporal.failure.ApplicationFailure;
import io.temporal.testing.TestWorkflowEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class PixivImportRetryTest {
    @Test @Timeout(45)
    void failedArchiveRecordsExactlyTheRequestedScopeAndCollection() {
        try (var env = TestWorkflowEnvironment.newInstance()) {
            var java = env.newWorker(PixivTasks.JAVA_QUEUE);
            var local = mock(PixivLocalActivity.class, withSettings().withoutAnnotations());
            var series = mock(PixivSeriesActivity.class, withSettings().withoutAnnotations());
            var crawl = mock(PixivCrawlActivity.class, withSettings().withoutAnnotations());
            when(local.maxSeriesChapters()).thenReturn(100);
            when(local.selectAccount()).thenReturn(new PixivLocalActivity.Selection(1, "test"));
            when(crawl.fetchNovel(any())).thenReturn(new Novel(42, "Chapter", "1", "Author",
                    List.of(), "", 99L, 1, "text", null));
            when(crawl.fetchSeries(any())).thenReturn(new SeriesResult(99, "Series", 1, false, null,
                    List.of(new Chapter(42, 1, "Chapter"))));
            when(crawl.stageChapter(any())).thenReturn(42L);
            when(local.archive(anyList(), any(), any(), anyBoolean()))
                    .thenThrow(ApplicationFailure.newNonRetryableFailure("failed", "ArchiveFailed"));
            when(series.archiveChapters(any()))
                    .thenThrow(ApplicationFailure.newNonRetryableFailure("failed", "ArchiveFailed"));
            java.registerWorkflowImplementationTypes(PixivImportWorkflowImpl.class, PixivStageWorkflowImpl.class);
            java.registerActivitiesImplementations(local, series);
            env.newWorker(PixivTasks.CRAWL_QUEUE).registerActivitiesImplementations(crawl);
            env.start();
            for (String mode : List.of("SINGLE", "MERGED", "SPLIT")) {
                var workflow = env.getWorkflowClient().newWorkflowStub(PixivImportWorkflow.class,
                        WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
                Long seriesId = mode.equals("SINGLE") ? null : 99L;
                Long collectionId = mode.equals("MERGED") ? null : 7L;
                assertThrows(WorkflowFailedException.class, () -> workflow.importNovel(
                        42, seriesId, collectionId, seriesId == null ? "MERGED" : mode));
                verify(local).recordImportFailure(eq(42L), eq(seriesId), eq(collectionId), eq(mode), anyString());
            }
        }
    }
}
