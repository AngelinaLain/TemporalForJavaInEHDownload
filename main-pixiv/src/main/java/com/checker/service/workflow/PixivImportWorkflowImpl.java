package com.checker.service.workflow;

import com.checker.service.activity.PixivLocalActivity;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Pixiv 作品导入工作流实现，负责抓取正文、落库、打包并导入 Komga。
 *
 * <p>仅在两次爬取活动之间切换账号，单个活动内不重试同一 token。</p>
 */
@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivImportWorkflowImpl implements PixivImportWorkflow {
    /** 爬取 Pixiv 的活动存根。 */
    private final PixivCrawlActivity crawl = Workflow.newActivityStub(PixivCrawlActivity.class,
            ActivityOptions.newBuilder().setTaskQueue(PixivTasks.CRAWL_QUEUE)
                    .setStartToCloseTimeout(Duration.ofMinutes(30))
                    // Account change is a workflow decision; do not retry the same token in an activity.
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build()).build());
    /** 读写作品元数据的本地活动存根。 */
    private final PixivLocalActivity local = Workflow.newActivityStub(PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofMinutes(5))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build()).build());
    /** 打包与归档的本地活动存根，耗时较长。 */
    private final PixivLocalActivity archive = Workflow.newActivityStub(PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofMinutes(30))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build()).build());

    /**
     * 导入单篇作品或整个系列。
     *
     * @param novelId          作品 ID，必须大于 0
     * @param seriesId         系列 ID，系列导入时必填
     * @param collectionId     目标收藏夹主键，可为空
     * @param seriesImportMode 系列导入模式，取值 MERGED 或 SPLIT
     * @return 归档文件的最终路径
     * @throws ApplicationFailure    参数非法或重试后仍无可用账号时抛出
     * @throws IllegalStateException 抓取结果为空、分页异常或归档结果不完整时抛出
     */
    @Override
    public String importNovel(long novelId, Long seriesId, Long collectionId, String seriesImportMode) {
        if (novelId <= 0) throw ApplicationFailure.newNonRetryableFailure("作品 ID 非法", "InvalidRequest");
        boolean split = "SPLIT".equals(seriesImportMode);
        if (split && seriesId == null) throw ApplicationFailure.newNonRetryableFailure("SPLIT 模式必须指定系列", "InvalidRequest");
        boolean guardedSplit = split && Workflow.getVersion("pixiv-split-coverage", Workflow.DEFAULT_VERSION, 1) == 1;
        List<String> legacyPaths = split && !guardedSplit ? local.mergedSeriesPaths(seriesId) : List.of();
        boolean recording = !guardedSplit;
        if (recording) local.fetching(novelId);
        List<PixivCrawlActivity.Novel> novels = new ArrayList<>();
        Set<Long> importedIds = new HashSet<>();
        boolean allChaptersImported = false;
        try {
            List<PixivLocalActivity.MergedChapter> previous = guardedSplit ? local.mergedChapters(seriesId) : List.of();
            String seriesTitle = null;
            if (seriesId == null) {
                PixivCrawlActivity.Novel novel = withAccount(token -> crawl.fetchNovel(new PixivCrawlActivity.NovelRequest(novelId, token)));
                if (novel == null || novel.content() == null) throw new IllegalStateException("作品正文为空");
                novels.add(novel);
            } else {
                int chapterLimit = local.maxSeriesChapters();
                Set<Long> seen = new HashSet<>();
                int expected = 0;
                Integer order = null;
                do {
                    Integer cursor = order;
                    PixivCrawlActivity.SeriesResult page = withAccount(token ->
                            crawl.fetchSeries(new PixivCrawlActivity.SeriesRequest(seriesId, cursor, token)));
                    if (page == null || page.chapters() == null) throw incompleteSeries();
                    if (guardedSplit) {
                        if (page.seriesId() != seriesId || (expected > 0 && page.totalNovels() > 0
                                && expected != page.totalNovels())) throw incompleteSeries();
                        if (page.totalNovels() > 0) expected = page.totalNovels();
                    }
                    seriesTitle = page.seriesTitle();
                    for (PixivCrawlActivity.Chapter chapter : page.chapters()) {
                        if (!seen.add(chapter.novelId())) continue;
                        if (seen.size() > chapterLimit)
                            throw ApplicationFailure.newNonRetryableFailure("系列章节数超出上限", "SeriesTooLarge");
                        PixivCrawlActivity.Novel novel = withAccount(token -> crawl.fetchNovel(
                                new PixivCrawlActivity.NovelRequest(chapter.novelId(), token)));
                        if (novel == null || novel.content() == null) throw incompleteSeries();
                        if (guardedSplit && (novel.novelId() != chapter.novelId() || novel.content().isBlank()))
                            throw incompleteSeries();
                        novel = new PixivCrawlActivity.Novel(novel.novelId(), novel.title(), novel.authorId(),
                                novel.authorName(), novel.tags(), novel.caption(), seriesId,
                                chapter.seriesOrder(), novel.content(), novel.coverUrl(), novel.embeddedImages(), novel.details());
                        novels.add(novel);
                        if (!guardedSplit) local.saveNovel(novel, seriesTitle);
                    }
                    if (!page.hasNext()) break;
                    if (page.nextLastOrder() == null || page.nextLastOrder().equals(order)
                            || (guardedSplit && order != null && page.nextLastOrder() < order))
                        throw incompleteSeries();
                    order = page.nextLastOrder();
                } while (true);
                if (guardedSplit) {
                    if (seen.isEmpty() || (expected > 0 && expected != seen.size())
                            || (expected == 0 && !previous.isEmpty())
                            || previous.stream().anyMatch(old -> !seen.contains(old.novelId())))
                        throw incompleteSeries();
                    recording = true;
                    local.fetching(novelId);
                }
                novels.sort(Comparator.comparing(PixivCrawlActivity.Novel::seriesOrder,
                        Comparator.nullsLast(Comparator.naturalOrder())));
            }
            if (novels.isEmpty()) throw new IllegalStateException("未找到任何章节");
            for (PixivCrawlActivity.Novel novel : novels) local.saveNovel(novel, seriesTitle);
            if (split) {
                local.packaging(novels);
                List<com.checker.manager.archive.PixivArchiveManager.Result> results =
                        archive.archiveSplit(novels, seriesTitle, collectionId);
                if (results == null || results.size() != novels.size() || (guardedSplit &&
                        (results.stream().anyMatch(r -> r == null || r.bookId() == null || r.bookId().isBlank()
                                || r.path() == null || r.path().isBlank())
                        || results.stream().map(r -> r.bookId()).distinct().count() != novels.size()
                        || results.stream().map(r -> r.path()).distinct().count() != novels.size())))
                    throw ApplicationFailure.newNonRetryableFailure("Komga 拆分结果不完整", "IncompleteSplit");
                String firstPath = null;
                for (int index = 0; index < novels.size(); index++) {
                    PixivCrawlActivity.Novel chapter = novels.get(index);
                    List<PixivCrawlActivity.Novel> one = List.of(chapter);
                    com.checker.manager.archive.PixivArchiveManager.Result result =
                            results.get(index);
                    local.imported(one, result.path(), result.bookId(), collectionId, result.komgaCollectionId());
                    importedIds.add(chapter.novelId());
                    if (firstPath == null) firstPath = result.path();
                }
                allChaptersImported = true;
                // 新流程只清理已核对章节的确切路径。旧历史仍需重放原有的 Activity 调用。
                List<String> paths = guardedSplit
                        ? previous.stream().map(PixivLocalActivity.MergedChapter::path).distinct().toList()
                        : legacyPaths;
                for (String path : paths) archive.removeMergedSeries(seriesId, path);
                if (!guardedSplit) archive.removeMergedSeries(seriesId, firstPath);
                return firstPath;
            }
            local.packaging(novels);
            com.checker.manager.archive.PixivArchiveManager.Result result =
                    archive.archive(novels, seriesTitle, collectionId, false);
            local.imported(novels, result.path(), result.bookId(), collectionId, result.komgaCollectionId());
            return result.path();
        } catch (RuntimeException e) {
            String message = e instanceof ActivityFailure failure &&
                    failure.getCause() instanceof ApplicationFailure app &&
                    "InvalidNovelMetadataException".equals(app.getType())
                    ? app.getOriginalMessage() : e instanceof ActivityFailure ? "Pixiv 活动调用失败" :
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (!allChaptersImported) {
                if (seriesId != null) local.failedSeries(seriesId);
                if (!recording) throw e;
                if (!importedIds.contains(novelId)) local.failed(novelId, message);
                for (PixivCrawlActivity.Novel novel : novels)
                    if (novel.novelId() != novelId && !importedIds.contains(novel.novelId())) local.failed(novel.novelId(), message);
            }
            throw e;
        }
    }

    private static ApplicationFailure incompleteSeries() {
        return ApplicationFailure.newNonRetryableFailure("系列章节不完整，保留旧合并本", "IncompleteSeries");
    }

    /**
     * 在账号池内选择账号执行请求，并按异常类型回写账号状态。
     *
     * @param request 以 refresh token 为参数的请求函数
     * @param <T>     请求返回值类型
     * @return 请求结果
     */
    private <T> T withAccount(Function<String, T> request) {
        for (int attempt = 0; attempt < 20; attempt++) {
            PixivLocalActivity.Selection account;
            try {
                account = local.selectAccount();
            } catch (ActivityFailure unavailable) {
                if (!(unavailable.getCause() instanceof ApplicationFailure failure) ||
                        !failure.getType().endsWith("NoAvailablePixivAccountException")) throw unavailable;
                Workflow.sleep(Duration.ofMinutes(5));
                continue;
            }
            try {
                return request.apply(account.refreshToken());
            } catch (ActivityFailure failure) {
                String type = failure.getCause() instanceof ApplicationFailure app ? app.getType() : "";
                switch (type) {
                    case "RateLimitException" -> local.rateLimited(account.accountId());
                    case "TokenExpiredException" -> local.expired(account.accountId());
                    case "IpBlockedException" -> {
                        PixivIpAlert.notifyBlocked("导入");
                        throw failure;
                    }
                    default -> throw failure;
                }
                Workflow.sleep(Duration.ofSeconds(Math.min(300, 5L << Math.min(attempt, 6))));
            }
        }
        throw ApplicationFailure.newNonRetryableFailure("重试后仍无可用 Pixiv 账号", "AccountsExhausted");
    }

}
