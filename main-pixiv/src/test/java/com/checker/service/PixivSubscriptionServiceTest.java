package com.checker.service;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.manager.collection.PixivCollectionManager;
import com.checker.manager.subscription.PixivSubscriptionManager;
import com.checker.model.dataobject.PixivSubscription;
import com.checker.service.workflow.PixivSeriesLookupWorkflow;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PixivSubscriptionServiceTest {
    private final PixivSubscriptionManager manager = mock(PixivSubscriptionManager.class);
    private final PixivNovelService search = mock(PixivNovelService.class);
    private final PixivSubscriptionService service = new PixivSubscriptionService(manager, null, search, null);

    private PixivSubscription searchSubscription(String mode) {
        var sub = new PixivSubscription();
        sub.setId(7L);
        sub.setScope("SEARCH");
        sub.setMaxPages(1);
        sub.setAutoImport(true);
        sub.setInitialMode(mode);
        when(manager.get(7)).thenReturn(sub);
        var novel = new PixivCrawlActivity.Novel(42, "Book", "1", "Name", List.of(), "",
                null, null, null, null, java.util.Map.of());
        when(search.search(any())).thenReturn(new PixivCrawlActivity.SearchResult(false, 0, List.of(novel)),
                new PixivCrawlActivity.SearchResult(false, 0, List.of()));
        return sub;
    }

    @Test void failedLaunchRetriesEvenAfterBookLeavesSearchPage() {
        searchSubscription("CURRENT");
        when(manager.pendingSearch(7, true)).thenReturn(List.of(42L, 43L)).thenReturn(List.of(42L));
        when(manager.claimImport(eq(7L), anyLong())).thenReturn(true);
        when(search.importNovel(42, null, null, "MERGED"))
                .thenThrow(new IllegalStateException("offline")).thenReturn("ok");
        assertThrows(IllegalStateException.class, () -> service.pollNow(7));
        verify(manager).enqueue(7, 42, null, "Book");
        verify(manager).launchFailed(7, 42);
        verify(search).importNovel(43, null, null, "MERGED");
        service.pollNow(7);
        verify(search, times(2)).importNovel(42, null, null, "MERGED");
        verify(manager).success(7);
    }

    @Test void newOnlyRecordsBaselineAndRetriesOnlyQueuedBooks() {
        var sub = searchSubscription("NEW_ONLY");
        when(manager.pendingSearch(7, false)).thenReturn(List.of()).thenReturn(List.of(43L));
        when(manager.claimImport(7, 43)).thenReturn(true);
        service.pollNow(7);
        verify(manager).discover(7, 42, null, "Book");
        verify(manager, never()).enqueue(anyLong(), anyLong(), any(), any());
        verify(search, never()).importNovel(anyLong(), any(), any(), any());
        sub.setInitialScanDone(true);
        service.pollNow(7);
        verify(search).importNovel(43, null, null, "MERGED");
    }

    @Test void alreadyClaimedAndDisabledImportsAreSkipped() {
        var sub = searchSubscription("CURRENT");
        when(manager.pendingSearch(7, true)).thenReturn(List.of(42L));
        when(manager.claimImport(7, 42)).thenReturn(false);
        service.pollNow(7);
        sub.setAutoImport(false);
        service.pollNow(7);
        verify(manager, times(1)).pendingSearch(7, true);
        verify(search, never()).importNovel(anyLong(), any(), any(), any());
    }

    @Test
    void currentModeBackfillsAlreadyDiscoveredSeries() {
        PixivSubscriptionManager subscriptions = mock(PixivSubscriptionManager.class);
        PixivCollectionManager collections = mock(PixivCollectionManager.class);
        PixivNovelService novels = mock(PixivNovelService.class);
        WorkflowClient workflows = mock(WorkflowClient.class);
        PixivSeriesLookupWorkflow lookup = mock(PixivSeriesLookupWorkflow.class);
        PixivSubscription subscription = new PixivSubscription();
        subscription.setId(3L);
        subscription.setScope("SERIES");
        subscription.setSeriesId(1460712L);
        subscription.setCollectionId(2L);
        subscription.setMaxPages(1);
        subscription.setAutoImport(true);
        subscription.setInitialMode("CURRENT");
        subscription.setSeriesImportMode("MERGED");
        subscription.setInitialScanDone(true);
        when(subscriptions.get(3)).thenReturn(subscription);
        when(subscriptions.hasPending(3)).thenReturn(true);
        when(workflows.newWorkflowStub(eq(PixivSeriesLookupWorkflow.class), any(WorkflowOptions.class)))
                .thenReturn(lookup);
        when(lookup.series(1460712L, null)).thenReturn(new PixivCrawlActivity.SeriesResult(
                1460712L, "Series", 1, false, null, List.of(new PixivCrawlActivity.Chapter(42L, 1, "Chapter"))));
        new PixivSubscriptionService(subscriptions, collections, novels, workflows).pollNow(3);
        verify(novels).importNovel(42L, 1460712L, 2L, "MERGED");
        verify(subscriptions).statusBySeries(1460712L, "IMPORTING");
        verify(subscriptions).success(3L);
    }

    @Test
    void seriesLaunchFailureDoesNotLeaveChaptersImporting() {
        PixivSubscriptionManager subscriptions = mock(PixivSubscriptionManager.class);
        PixivNovelService novels = mock(PixivNovelService.class);
        WorkflowClient workflows = mock(WorkflowClient.class);
        PixivSeriesLookupWorkflow lookup = mock(PixivSeriesLookupWorkflow.class);
        PixivSubscription subscription = new PixivSubscription();
        subscription.setId(4L);
        subscription.setScope("SERIES");
        subscription.setSeriesId(12839931L);
        subscription.setMaxPages(1);
        subscription.setAutoImport(true);
        subscription.setInitialMode("CURRENT");
        subscription.setSeriesImportMode("SPLIT");
        when(subscriptions.get(4)).thenReturn(subscription);
        when(subscriptions.discover(4L, 42L, 12839931L, "Chapter")).thenReturn(1);
        when(workflows.newWorkflowStub(eq(PixivSeriesLookupWorkflow.class), any(WorkflowOptions.class)))
                .thenReturn(lookup);
        when(lookup.series(12839931L, null)).thenReturn(new PixivCrawlActivity.SeriesResult(
                12839931L, "Series", 1, false, null, List.of(new PixivCrawlActivity.Chapter(42L, 1, "Chapter"))));
        when(novels.importNovel(42L, 12839931L, null, "SPLIT"))
                .thenThrow(new IllegalStateException("Cannot start"));

        assertThrows(IllegalStateException.class, () ->
                new PixivSubscriptionService(subscriptions, mock(PixivCollectionManager.class), novels, workflows)
                        .pollNow(4));

        verify(subscriptions).statusBySeries(12839931L, "IMPORTING");
        verify(subscriptions).statusBySeries(12839931L, "FAILED");
        verify(subscriptions).failure(4L, "Cannot start");
    }
}
