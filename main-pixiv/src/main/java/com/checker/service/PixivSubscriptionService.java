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

/**
 * Pixiv 订阅服务，负责订阅维护、到期轮询与自动导入。
 *
 * <p>依赖数据库抢占保证多个实例不会重复轮询同一条订阅。</p>
 */
@Service
public class PixivSubscriptionService {
    private static final Logger LOG = LoggerFactory.getLogger(PixivSubscriptionService.class);
    private final PixivSubscriptionManager subscriptions;
    private final PixivCollectionManager collections;
    private final PixivNovelService novels;
    private final WorkflowClient workflows;

    /**
     * 构造订阅服务。
     *
     * @param subscriptions 订阅数据管理器
     * @param collections   收藏夹数据管理器
     * @param novels        作品服务
     * @param workflows     Temporal 工作流客户端
     */
    public PixivSubscriptionService(PixivSubscriptionManager subscriptions, PixivCollectionManager collections,
                                    PixivNovelService novels, WorkflowClient workflows) {
        this.subscriptions = subscriptions; this.collections = collections; this.novels = novels; this.workflows = workflows;
    }

    /**
     * 查询全部订阅。
     *
     * @return 订阅列表
     */
    public List<PixivSubscription> list() { return subscriptions.list(); }

    /**
     * 查询订阅下的明细。
     *
     * @param id 订阅主键
     * @return 订阅明细列表，按发现时间倒序
     */
    public List<PixivSubscriptionItem> items(long id) { return subscriptions.items(id); }

    /**
     * 新增订阅，并写入创建时选中的作品。
     *
     * @param request 订阅信息，含目标收藏夹与选中作品
     * @return 新建的订阅
     */
    public PixivSubscription create(PixivSubscriptionRequest request) {
        validateCollection(request.collectionId());
        validateSelection(request.selectedNovelIds());
        PixivSubscription saved = subscriptions.save(null, request);
        seedSelection(saved, request.selectedNovelIds());
        return saved;
    }

    /**
     * 修改订阅，系列导入模式变化时触发既有作品重建。
     *
     * @param id      订阅主键
     * @param request 订阅信息
     * @return 修改后的订阅
     */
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
    /**
     * 删除订阅。
     *
     * @param id 订阅主键
     */
    public void delete(long id) { subscriptions.delete(id); }
    private void validateCollection(Long id) { if (id != null) collections.get(id); }
    private void seedSelection(PixivSubscription subscription, List<Long> ids) {
        if (ids == null) return;
        for (Long novelId : ids.stream().distinct().toList()) {
            if (Boolean.TRUE.equals(subscription.getAutoImport())) {
                if (subscriptions.enqueue(subscription.getId(), novelId, null, "Pixiv #" + novelId))
                    startImport(subscription, novelId, null);
            } else subscriptions.discover(subscription.getId(), novelId, null, "Pixiv #" + novelId);
        }
    }
    private void validateSelection(List<Long> ids) {
        if (ids == null) return;
        if (ids.size() > 100) throw new IllegalArgumentException("选中的作品过多");
        if (ids.stream().anyMatch(id -> id == null || id <= 0)) throw new IllegalArgumentException("作品 ID 非法");
    }
    /**
     * 定时轮询到期订阅，每轮最多处理 3 条。
     *
     * <p>数据库抢占保证多实例部署时同一条订阅不会被重复轮询。</p>
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void pollDue() {
        for (int i = 0; i < 3; i++) {
            PixivSubscription due = subscriptions.claimDue();
            if (due == null) return;
            pollClaimed(due, false);
        }
    }
    /**
     * 立即轮询指定订阅。
     *
     * @param id 订阅主键
     * @throws IllegalStateException 轮询失败时抛出，异常信息携带原始失败原因
     */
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
            if (reportFailure) throw new IllegalStateException("Pixiv 订阅检查失败：" + failure.getMessage(), failure);
        }
    }
    private void pollSearch(PixivSubscription subscription) {
        int offset = 0;
        Set<Long> seen = new HashSet<>();
        boolean first = !Boolean.TRUE.equals(subscription.getInitialScanDone());
        for (int page = 0; page < subscription.getMaxPages(); page++) {
            PixivCrawlActivity.SearchResult result = novels.search(new PixivSearchFilterRequest(
                    subscription.getKeyword(), subscriptions.tags(subscription), subscription.getAuthorId(),
                    subscription.getAuthorName(), subscription.getSearchTarget(), "date_desc", offset, subscriptions.options(subscription)));
            if (result.authors() != null && !result.authors().isEmpty())
                throw new IllegalArgumentException("作者名不唯一，请改用作者 ID");
            if (result.novels() == null) break;
            for (PixivCrawlActivity.Novel novel : result.novels()) {
                if (novel.novelId() <= 0 || !seen.add(novel.novelId())) continue;
                if (Boolean.TRUE.equals(subscription.getAutoImport())
                        && (!first || "CURRENT".equals(subscription.getInitialMode())))
                    subscriptions.enqueue(subscription.getId(), novel.novelId(), novel.seriesId(), novel.title());
                else
                    subscriptions.discover(subscription.getId(), novel.novelId(), novel.seriesId(), novel.title());
            }
            if (!result.hasNext() || result.nextOffset() <= offset) break;
            offset = result.nextOffset();
        }
        if (!Boolean.TRUE.equals(subscription.getAutoImport())) return;
        // 即使作品已翻出当前搜索页，也能在后续轮询补偿。单篇失败不能挡住其他作品。
        RuntimeException firstFailure = null;
        for (long id : subscriptions.pendingSearch(subscription.getId(), "CURRENT".equals(subscription.getInitialMode()))) {
            try {
                startImport(subscription, id, null);
            } catch (RuntimeException failure) {
                if (firstFailure == null) firstFailure = failure;
            }
        }
        if (firstFailure != null) throw firstFailure;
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
        else if (!subscriptions.claimImport(subscription.getId(), novelId)) return;
        try {
            novels.importNovel(novelId, seriesId, subscription.getCollectionId(),
                    seriesId == null ? "MERGED" : subscription.getSeriesImportMode());
        } catch (RuntimeException failure) {
            if (seriesId != null) subscriptions.statusBySeries(seriesId, "FAILED");
            else subscriptions.launchFailed(subscription.getId(), novelId);
            throw failure;
        }
    }
}
