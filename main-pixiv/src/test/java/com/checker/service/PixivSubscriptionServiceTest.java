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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PixivSubscriptionServiceTest {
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
        verify(subscriptions).status(3L, 42L, "IMPORTING");
        verify(subscriptions).success(3L);
    }
}
