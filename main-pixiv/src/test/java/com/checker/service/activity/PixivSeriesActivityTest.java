package com.checker.service.activity;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.Novel;
import com.checker.config.PixivTemporalCodecConfig;
import com.checker.manager.archive.PixivArchiveManager;
import com.checker.manager.archive.PixivArchiveManager.Result;
import com.checker.service.activity.PixivSeriesActivity.Batch;
import com.checker.service.activity.PixivSeriesActivity.Ref;
import io.temporal.activity.ActivityInfo;
import io.temporal.api.common.v1.ActivityType;
import io.temporal.api.history.v1.ActivityTaskScheduledEventAttributes;
import io.temporal.api.history.v1.HistoryEvent;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.failure.ApplicationFailure;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PixivSeriesActivityTest {
    private final PixivLocalActivity local = mock(PixivLocalActivity.class);
    private final PixivArchiveManager archive = mock(PixivArchiveManager.class);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final PixivSeriesActivityImpl series = new PixivSeriesActivityImpl(null, local, archive, null, null, tx);
    private final List<Ref> refs = List.of(new Ref(1, 1), new Ref(2, 2));

    private Novel chapter(long id) {
        return new Novel(id, "Chapter", "7", "Author", List.of(), "", 99L, (int) id, "正文", null);
    }

    @Test void readsOnlyEncryptedSaveEventsForCurrentRun() {
        var client = mock(WorkflowClient.class);
        var info = mock(ActivityInfo.class);
        when(info.getWorkflowId()).thenReturn("workflow");
        when(info.getRunId()).thenReturn("run");
        var codec = new PixivTemporalCodecConfig().pixivDataConverter("test-pixiv-master-key");
        when(client.getOptions()).thenReturn(WorkflowClientOptions.newBuilder().setDataConverter(codec).build());
        var event = HistoryEvent.newBuilder().setActivityTaskScheduledEventAttributes(
                ActivityTaskScheduledEventAttributes.newBuilder()
                        .setActivityType(ActivityType.newBuilder().setName("SaveNovel"))
                        .setInput(codec.toPayloads(chapter(1), "Title").orElseThrow())).build();
        when(client.streamHistory("workflow", "run")).thenReturn(Stream.of(HistoryEvent.getDefaultInstance(), event));
        var reader = new PixivChapterStore(null, null, null, client).legacy(info);
        assertEquals("正文", reader.apply(1).content());
        assertNull(reader.apply(2));
    }

    @Test void refusesMissingReplacedOrUnverifiedChapters() {
        when(local.mergedChapters(99)).thenReturn(List.of(new PixivLocalActivity.MergedChapter(3, "old")));
        assertThrows(ApplicationFailure.class, () -> series.checkSplitCoverage(99, 2, refs));
        when(local.mergedChapters(99)).thenReturn(List.of(new PixivLocalActivity.MergedChapter(1, "old")));
        assertThrows(ApplicationFailure.class, () -> series.checkSplitCoverage(99, 0, refs));
        assertEquals(List.of("old"), series.checkSplitCoverage(99, 2, refs));
        assertThrows(ApplicationFailure.class, () ->
                series.publish(new Batch(99, "S", null, true, false, refs), id -> chapter(1)));
        verifyNoInteractions(archive, tx);
    }

    @Test void duplicateBookIdsBlockWholeSplitAndMergedBooksKeepOrdering() {
        when(archive.archiveSplit(any(), any(), any())).thenReturn(List.of(
                new Result("1", "shared", null), new Result("2", "shared", null)));
        assertThrows(IllegalStateException.class, () ->
                series.publish(new Batch(99, "S", null, true, true, refs), this::chapter));
        verifyNoInteractions(tx);
        when(archive.archive(any(), eq("S"), isNull(), eq(false))).thenReturn(new Result("s.epub", "s", null));
        assertEquals("s.epub", series.publish(new Batch(99, "S", null, false, true, refs), this::chapter));
        verify(archive).archive(List.of(chapter(1), chapter(2)), "S", null, false);
    }
}
