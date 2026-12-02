package com.checker.service;

import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
import com.checker.manager.collection.PixivCollectionManager;
import com.checker.manager.subscription.PixivSubscriptionManager;
import com.checker.model.dataobject.PixivSubscription;
import com.checker.model.dataobject.PixivSubscriptionItem;
import com.checker.model.dto.PixivSearchFilterRequest;
import com.checker.model.dto.PixivSubscriptionRequest;
import com.checker.service.workflow.PixivSeriesLookupWorkflow;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class PixivSubscriptionService {
    private static final Logger LOG = LoggerFactory.getLogger(PixivSubscriptionService.class);
    private final PixivSubscriptionManager subscriptions;
    private final PixivCollectionManager collections;
    private final PixivNovelService novels;
    private final WorkflowClient workflows;
    public PixivSubscriptionService(PixivSubscriptionManager subscriptions, PixivCollectionManager collections,
                                    PixivNovelService novels, WorkflowClient workflows) {
        this.subscriptions = subscriptions; this.collections = collections; this.novels = novels; this.workflows = workflows;
    }
    public List<PixivSubscription> list() { return subscriptions.list(); }
    public List<PixivSubscriptionItem> items(long id) { return subscriptions.items(id); }
    public PixivSubscription create(PixivSubscriptionRequest request) {
        validateCollection(request.collectionId());
        validateSelection(request.selectedNovelIds());
        PixivSubscription saved = subscriptions.save(null, request);
        seedSelection(saved, request.selectedNovelIds());
        return saved;
    }
    public PixivSubscription update(long id, PixivSubscriptionRequest request) {
        validateCollection(request.collectionId());
        PixivSubscription previous = subscriptions.get(id);
        PixivSubscription saved = subscriptions.save(id, request);
        // A format switch is an explicit request to rebuild the existing series, even if RSS found no new chapter.
        if ("SERIES".equals(saved.getScope()) && Boolean.TRUE.equals(saved.getAutoImport())
                && !java.util.Objects.equals(previous.getSeriesImportMode(), saved.getSeriesImportMode())) {
            subscriptions.items(id).stream().map(PixivSubscriptionItem::getNovelId)
                    .filter(java.util.Objects::nonNull).findFirst()
                    .ifPresent(novelId -> startImport(saved, novelId, saved.getSeriesId()));
        }
        return saved;
    }
    public void delete(long id) { subscriptions.delete(id); }
    private void validateCollection(Long id) { if (id != null) collections.get(id); }
    private void seedSelection(PixivSubscription subscription, List<Long> ids) {
        if (ids == null) return;
        for (Long novelId : ids.stream().distinct().toList()) {
            if (subscriptions.discover(subscription.getId(), novelId, null, "Pixiv #" + novelId) > 0
                    && Boolean.TRUE.equals(subscription.getAutoImport()))
                startImport(subscription, novelId, null);
        }
    }
    private void validateSelection(List<Long> ids) {
        if (ids == null) return;
        if (ids.size() > 100) throw new IllegalArgumentException("Too many selected novels");
        if (ids.stream().anyMatch(id -> id == null || id <= 0)) throw new IllegalArgumentException("Invalid novel ID");
    }
    /** The database claim allows several main-pixiv instances to run without polling the same feed twice. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void pollDue() {
        for (int i = 0; i < 3; i++) {
            PixivSubscription due = subscriptions.claimDue();
            if (due == null) return;
            pollClaimed(due, false);
        }
    }
    public void pollNow(long id) {
        PixivSubscription subscription = subscriptions.get(id);
        subscriptions.claim(id);
        pollClaimed(subscription, true);
    }
    private void pollClaimed(PixivSubscription subscription, boolean reportFailure) {
        try {
            if ("SERIES".equals(subscription.getScope())) pollSeries(subscription);
            else pollSearch(subscription);
            subscriptions.success(subscription.getId());
        } catch (Exception failure) {
            subscriptions.failure(subscription.getId(), failure.getMessage());
            LOG.warn("Pixiv subscription {} failed: {}", subscription.getId(), failure.toString());
            if (reportFailure) throw new IllegalStateException("Pixiv subscription check failed: " + failure.getMessage(), failure);
        }
    }
    private void pollSearch(PixivSubscription subscription) {
        int offset = 0;
        Set<Long> seen = new HashSet<>();
        boolean first = !Boolean.TRUE.equals(subscription.getInitialScanDone());
        for (int page = 0; page < subscription.getMaxPages(); page++) {
            PixivCrawlActivity.SearchResult result = novels.search(new PixivSearchFilterRequest(
                    subscription.getKeyword(), subscriptions.tags(subscription), subscription.getAuthorId(),
                    subscription.getAuthorName(), subscription.getSearchTarget(), "date_desc", offset));
            if (result.novels() == null) break;
            for (PixivCrawlActivity.Novel novel : result.novels()) {
                if (novel.novelId() <= 0 || !seen.add(novel.novelId())) continue;
                boolean fresh = subscriptions.discover(subscription.getId(), novel.novelId(), novel.seriesId(), novel.title()) > 0;
                if (fresh && Boolean.TRUE.equals(subscription.getAutoImport())
                        && (!first || "CURRENT".equals(subscription.getInitialMode())))
                    startImport(subscription, novel.novelId(), null);
            }
            if (!result.hasNext() || result.nextOffset() <= offset) break;
            offset = result.nextOffset();
        }
    }
    private void pollSeries(PixivSubscription subscription) {
        Integer lastOrder = null;
        Long firstNovel = null;
        boolean changed = false;
        boolean first = !Boolean.TRUE.equals(subscription.getInitialScanDone());
        Set<Long> seen = new HashSet<>();
        for (int page = 0; page < subscription.getMaxPages(); page++) {
            PixivSeriesLookupWorkflow workflow = workflows.newWorkflowStub(PixivSeriesLookupWorkflow.class,
                    WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
            PixivCrawlActivity.SeriesResult result = workflow.series(subscription.getSeriesId(), lastOrder);
            if (result.chapters() == null) break;
            for (PixivCrawlActivity.Chapter chapter : result.chapters()) {
                if (chapter.novelId() <= 0 || !seen.add(chapter.novelId())) continue;
                if (firstNovel == null) firstNovel = chapter.novelId();
                changed |= subscriptions.discover(subscription.getId(), chapter.novelId(), subscription.getSeriesId(),
                        chapter.title()) > 0;
            }
            if (!result.hasNext() || result.nextLastOrder() == null
                    || result.nextLastOrder().equals(lastOrder)) break;
            lastOrder = result.nextLastOrder();
        }
        boolean includeCurrent = "CURRENT".equals(subscription.getInitialMode());
        boolean discoveredNow = changed && (!first || includeCurrent);
        boolean needsBackfill = includeCurrent && subscriptions.hasPending(subscription.getId())
                && !subscriptions.isImporting(subscription.getId());
        if (firstNovel != null && Boolean.TRUE.equals(subscription.getAutoImport())
                && (discoveredNow || needsBackfill))
            startImport(subscription, firstNovel, subscription.getSeriesId());
    }
    private void startImport(PixivSubscription subscription, long novelId, Long seriesId) {
        if (seriesId != null) subscriptions.statusBySeries(seriesId, "IMPORTING");
        try {
            novels.importNovel(novelId, seriesId, subscription.getCollectionId(),
                    seriesId == null ? "MERGED" : subscription.getSeriesImportMode());
            if (seriesId == null) subscriptions.status(subscription.getId(), novelId, "IMPORTING");
        } catch (RuntimeException failure) {
            if (seriesId != null) subscriptions.statusBySeries(seriesId, "FAILED");
            throw failure;
        }
    }
}
