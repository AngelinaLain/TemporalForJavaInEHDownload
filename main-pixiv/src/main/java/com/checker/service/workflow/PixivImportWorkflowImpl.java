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

/** Keeps crawl requests serialized by the Python queue, and switches accounts only between activities. */
@WorkflowImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivImportWorkflowImpl implements PixivImportWorkflow {
    private final PixivCrawlActivity crawl = Workflow.newActivityStub(PixivCrawlActivity.class,
            ActivityOptions.newBuilder().setTaskQueue(PixivTasks.CRAWL_QUEUE)
                    .setStartToCloseTimeout(Duration.ofMinutes(3))
                    // Account change is a workflow decision; do not retry the same token in an activity.
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(1).build()).build());
    private final PixivLocalActivity local = Workflow.newActivityStub(PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofMinutes(5))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build()).build());
    private final PixivLocalActivity archive = Workflow.newActivityStub(PixivLocalActivity.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofMinutes(30))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build()).build());

    @Override
    public String importNovel(long novelId, Long seriesId, Long collectionId, String seriesImportMode) {
        if (novelId <= 0) throw ApplicationFailure.newNonRetryableFailure("Invalid novel ID", "InvalidRequest");
        boolean split = "SPLIT".equals(seriesImportMode);
        if (split && seriesId == null) throw ApplicationFailure.newNonRetryableFailure("Split mode requires a series", "InvalidRequest");
        List<String> mergedPaths = split ? local.mergedSeriesPaths(seriesId) : List.of();
        local.fetching(novelId);
        List<PixivCrawlActivity.Novel> novels = new ArrayList<>();
        Set<Long> importedIds = new HashSet<>();
        boolean allChaptersImported = false;
        try {
            String seriesTitle = null;
            if (seriesId == null) {
                PixivCrawlActivity.Novel novel = withAccount(token -> crawl.fetchNovel(new PixivCrawlActivity.NovelRequest(novelId, token)));
                if (novel == null || novel.content() == null) throw new IllegalStateException("Novel body is empty");
                novels.add(novel);
            } else {
                int chapterLimit = local.maxSeriesChapters();
                Set<Long> seen = new HashSet<>();
                Integer order = null;
                do {
                    Integer cursor = order;
                    PixivCrawlActivity.SeriesResult page = withAccount(token ->
                            crawl.fetchSeries(new PixivCrawlActivity.SeriesRequest(seriesId, cursor, token)));
                    if (page == null || page.chapters() == null) throw new IllegalStateException("Empty series page");
                    seriesTitle = page.seriesTitle();
                    for (PixivCrawlActivity.Chapter chapter : page.chapters()) {
                        if (!seen.add(chapter.novelId())) continue;
                        if (seen.size() > chapterLimit) throw new IllegalStateException("Series chapter limit exceeded");
                        PixivCrawlActivity.Novel novel = withAccount(token -> crawl.fetchNovel(
                                new PixivCrawlActivity.NovelRequest(chapter.novelId(), token)));
                        if (novel == null || novel.content() == null) throw new IllegalStateException("Series chapter body is empty");
                        novel = new PixivCrawlActivity.Novel(novel.novelId(), novel.title(), novel.authorId(),
                                novel.authorName(), novel.tags(), novel.caption(), seriesId,
                                chapter.seriesOrder(), novel.content(), novel.coverUrl(), novel.embeddedImages());
                        novels.add(novel);
                        local.saveNovel(novel, seriesTitle);
                    }
                    if (!page.hasNext()) break;
                    if (page.nextLastOrder() == null || page.nextLastOrder().equals(order)) {
                        throw new IllegalStateException("Series pagination did not advance");
                    }
                    order = page.nextLastOrder();
                } while (true);
                novels.sort(Comparator.comparing(PixivCrawlActivity.Novel::seriesOrder,
                        Comparator.nullsLast(Comparator.naturalOrder())));
            }
            if (novels.isEmpty()) throw new IllegalStateException("No chapters found");
            for (PixivCrawlActivity.Novel novel : novels) local.saveNovel(novel, seriesTitle);
            if (split) {
                local.packaging(novels);
                List<com.checker.manager.archive.PixivArchiveManager.Result> results =
                        archive.archiveSplit(novels, seriesTitle, collectionId);
                if (results.size() != novels.size()) throw new IllegalStateException("Incomplete Komga split result");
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
                // Every chapter is confirmed in Komga before the old combined EPUB is removed.
                for (String mergedPath : mergedPaths) archive.removeMergedSeries(seriesId, mergedPath);
                archive.removeMergedSeries(seriesId, firstPath);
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
                    ? app.getOriginalMessage() : e instanceof ActivityFailure ? "Pixiv activity failed" :
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (!allChaptersImported) {
                if (seriesId != null) local.failedSeries(seriesId);
                if (!importedIds.contains(novelId)) local.failed(novelId, message);
                for (PixivCrawlActivity.Novel novel : novels)
                    if (novel.novelId() != novelId && !importedIds.contains(novel.novelId())) local.failed(novel.novelId(), message);
            }
            throw e;
        }
    }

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
        throw ApplicationFailure.newNonRetryableFailure("No usable Pixiv account after retries", "AccountsExhausted");
    }

}
