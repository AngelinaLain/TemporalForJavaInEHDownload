package com.checker.service.activity;

import com.checker.common.temporal.pixiv.PixivCrawlActivity.Novel;
import com.checker.common.temporal.pixiv.PixivTasks;
import com.checker.manager.archive.PixivArchiveManager;
import com.checker.manager.archive.PixivArchiveManager.Result;
import com.checker.manager.collection.PixivCollectionManager;
import com.checker.manager.novel.PixivNovelManager;
import io.temporal.activity.Activity;
import io.temporal.failure.ApplicationFailure;
import io.temporal.spring.boot.ActivityImpl;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.LongFunction;
import java.util.stream.Collectors;

@Component
@ActivityImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivSeriesActivityImpl implements PixivSeriesActivity {
    private static final int SPLIT_BATCH = 75;
    private final PixivChapterStore store;
    private final PixivLocalActivity local;
    private final PixivArchiveManager archive;
    private final PixivCollectionManager collections;
    private final PixivNovelManager novels;
    private final TransactionTemplate transactions;

    public PixivSeriesActivityImpl(PixivChapterStore store, PixivLocalActivity local, PixivArchiveManager archive,
                                   PixivCollectionManager collections, PixivNovelManager novels,
                                   TransactionTemplate transactions) {
        this.store = store;
        this.local = local;
        this.archive = archive;
        this.collections = collections;
        this.novels = novels;
        this.transactions = transactions;
    }

    @Override
    public List<String> checkSplitCoverage(long seriesId, int expected, List<Ref> chapters) {
        var ids = chapters.stream().map(Ref::novelId).collect(Collectors.toSet());
        var previous = local.mergedChapters(seriesId);
        if (ids.isEmpty() || ids.size() != chapters.size() || (expected > 0 && expected != ids.size())
                || (expected <= 0 && !previous.isEmpty()) || previous.stream().anyMatch(old -> !ids.contains(old.novelId())))
            throw ApplicationFailure.newNonRetryableFailure("系列章节不完整，保留旧合并本", "IncompleteSeries");
        return previous.stream().map(PixivLocalActivity.MergedChapter::path).distinct().toList();
    }

    @Override
    public void seriesProgress(long novelId, long seriesId, String title, boolean failed) {
        novels.seriesProgress(novelId, seriesId, title, failed);
    }

    @Override
    public void discardChapters(List<Ref> chapters) {
        store.discard(Activity.getExecutionContext().getInfo().getRunId(), chapters);
    }

    @Override
    public String archiveChapters(Batch batch) {
        var info = Activity.getExecutionContext().getInfo();
        return publish(batch, batch.history() ? store.legacy(info) : id -> store.read(info.getRunId(), id));
    }

    String publish(Batch batch, LongFunction<Novel> reader) {
        String collection = batch.collectionId() == null ? null : collections.get(batch.collectionId()).getName();
        List<Novel> metadata = new ArrayList<>();
        List<Integer> lengths = new ArrayList<>();
        List<Result> results = new ArrayList<>();
        int count = batch.chapters().size();
        if (count == 0) throw new IllegalArgumentException("系列缺少章节");
        int size = batch.split() ? SPLIT_BATCH : count;
        for (int start = 0; start < count; start += size) {
            List<Novel> chapters = new ArrayList<>();
            for (Ref ref : batch.chapters().subList(start, Math.min(count, start + size))) {
                Novel n = reader.apply(ref.novelId());
                if (n == null || n.novelId() != ref.novelId() || n.content() == null || n.content().isBlank()
                        || (n.seriesId() != null && n.seriesId() != batch.seriesId()))
                    throw ApplicationFailure.newNonRetryableFailure("系列正文缺失或章节不匹配", "InvalidChapter");
                chapters.add(chapter(n, batch.seriesId(), ref.order(), true));
                metadata.add(chapter(n, batch.seriesId(), ref.order(), false));
                lengths.add(n.content().length());
            }
            if (batch.split()) results.addAll(archive.archiveSplit(chapters, batch.title(), collection));
            else results.add(archive.archive(chapters, batch.title(), collection, false));
        }
        int books = batch.split() ? count : 1;
        if (results.size() != books || results.stream().anyMatch(r -> r == null || r.path() == null || r.path().isBlank()
                || r.bookId() == null || r.bookId().isBlank()
                || (collection != null && (r.komgaCollectionId() == null || r.komgaCollectionId().isBlank())))
                || results.stream().map(Result::bookId).distinct().count() != books
                || results.stream().map(Result::path).distinct().count() != books)
            throw new IllegalStateException("Komga 系列确认结果不完整");

        // No database locks during file transfers or Komga scanning. Commit all references together.
        transactions.executeWithoutResult(tx -> {
            for (int i = 0; i < count; i++) {
                if (!batch.history()) novels.saveMetadata(metadata.get(i), batch.title(), lengths.get(i));
            }
            for (int i = 0; i < books; i++) {
                Result result = results.get(i);
                local.imported(batch.split() ? List.of(metadata.get(i)) : metadata, result.path(),
                        result.bookId(), batch.collectionId(), result.komgaCollectionId());
            }
        });
        return results.get(0).path();
    }

    private static Novel chapter(Novel n, long seriesId, Integer order, boolean includeBody) {
        return new Novel(n.novelId(), n.title(), n.authorId(), n.authorName(), n.tags(), n.caption(), seriesId, order,
                includeBody ? n.content() : null, n.coverUrl(), includeBody ? n.embeddedImages() : Map.of(), n.details());
    }
}
