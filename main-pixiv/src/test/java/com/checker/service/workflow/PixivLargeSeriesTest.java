package com.checker.service.workflow;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivCrawlActivity.*;
import com.checker.common.temporal.pixiv.PixivTasks;
import com.checker.config.PixivTemporalCodecConfig;
import com.checker.manager.archive.PixivArchiveManager;
import com.checker.manager.novel.PixivNovelManager;
import com.checker.service.activity.*;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestEnvironmentOptions;
import io.temporal.testing.TestWorkflowEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PixivLargeSeriesTest {
    @Test @Timeout(60)
    void largeSplitUsesOnlyReferencesAcrossBothQueues() {
        var converter = new PixivTemporalCodecConfig().pixivDataConverter("test-pixiv-master-key");
        try (var env = TestWorkflowEnvironment.newInstance(TestEnvironmentOptions.newBuilder()
                .setWorkflowClientOptions(WorkflowClientOptions.newBuilder().setDataConverter(converter).build()).build())) {
            var java = env.newWorker(PixivTasks.JAVA_QUEUE);
            var python = env.newWorker(PixivTasks.CRAWL_QUEUE);
            var local = mock(PixivLocalActivity.class, withSettings().withoutAnnotations());
            var crawl = mock(PixivCrawlActivity.class, withSettings().withoutAnnotations());
            var store = mock(PixivChapterStore.class);
            var db = mock(PixivNovelManager.class);
            var archive = mock(PixivArchiveManager.class);
            var tx = mock(TransactionTemplate.class, CALLS_REAL_METHODS);
            doAnswer(call -> {
                call.<org.springframework.transaction.support.TransactionCallback<?>>getArgument(0).doInTransaction(null);
                return null;
            }).when(tx).execute(any());
            var series = new PixivSeriesActivityImpl(store, local, archive, null, db, tx);
            var staged = new ConcurrentHashMap<String, Novel>();
            when(local.maxSeriesChapters()).thenReturn(500);
            when(local.selectAccount()).thenReturn(new PixivLocalActivity.Selection(1, "test"));
            when(crawl.fetchSeries(any())).thenAnswer(call -> {
                SeriesRequest r = call.getArgument(0);
                int start = r.lastOrder() == null ? 0 : r.lastOrder();
                int end = Math.min(start + 30, 67);
                return new SeriesResult(99, "Series", 67, end < 67, end, IntStream.rangeClosed(start + 1, end)
                        .mapToObj(i -> new Chapter(i, i, null)).toList());
            });
            when(crawl.stageChapter(any())).thenAnswer(call -> {
                StageRequest r = call.getArgument(0);
                staged.put(r.parentRunId() + r.novelId(), new Novel(r.novelId(), "Title", "1", "Author",
                        List.of("tag"), "", 99L, null, "文".repeat(60000), null));
                return r.novelId();
            });
            when(store.read(anyString(), anyLong())).thenAnswer(call -> staged.get(call.<String>getArgument(0) + call.getArgument(1)));
            when(archive.archiveSplit(anyList(), eq("Series"), isNull())).thenAnswer(call ->
                    call.<List<Novel>>getArgument(0).stream().filter(n -> n.content().length() == 60000)
                            .map(n -> new PixivArchiveManager.Result(n.seriesOrder() + ".epub", "b" + n.novelId(), null)).toList());
            java.registerWorkflowImplementationTypes(PixivImportWorkflowImpl.class, PixivStageWorkflowImpl.class);
            java.registerActivitiesImplementations(local, series);
            python.registerActivitiesImplementations(crawl);
            env.start();
            var client = env.getWorkflowClient();
            var workflow = client.newWorkflowStub(PixivImportWorkflow.class,
                    WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
            assertEquals("1.epub", workflow.importNovel(1, 99L, null, "SPLIT"));
            var execution = WorkflowStub.fromTyped(workflow).getExecution();
            verify(crawl, times(3)).fetchSeries(argThat(SeriesRequest::indexOnly));
            verify(crawl, never()).fetchNovel(any());
            verify(store).discard(eq(execution.getRunId()), anyList());
            verify(local, times(67)).imported(anyList(), anyString(), anyString(), isNull(), isNull());
            verify(db, times(67)).saveMetadata(any(), eq("Series"), eq(60000));
            var events = client.fetchHistory(execution.getWorkflowId()).getEvents();
            var children = events.stream().filter(e -> e.hasChildWorkflowExecutionStartedEventAttributes())
                    .map(e -> e.getChildWorkflowExecutionStartedEventAttributes().getWorkflowExecution()).toList();
            assertEquals(2, children.size());
            assertTrue(events.stream().allMatch(e -> e.getSerializedSize() < 16384));
            for (var child : children)
                assertTrue(client.streamHistory(child.getWorkflowId()).allMatch(e -> e.getSerializedSize() < 16384));
        }
    }
}
