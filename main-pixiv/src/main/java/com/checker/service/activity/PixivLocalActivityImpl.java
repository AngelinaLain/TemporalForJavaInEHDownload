package com.checker.service.activity;

import com.checker.manager.account.PixivAccountManager;
import com.checker.manager.archive.PixivArchiveManager;
import com.checker.manager.collection.PixivCollectionManager;
import com.checker.manager.novel.PixivNovelManager;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
import io.temporal.spring.boot.ActivityImpl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.util.List;

@Component
@ActivityImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivLocalActivityImpl implements PixivLocalActivity {
    private final PixivAccountManager accounts;
    private final PixivNovelManager novels;
    private final PixivArchiveManager archive;
    private final PixivCollectionManager collections;
    private final int maxSeriesChapters;

    public PixivLocalActivityImpl(PixivAccountManager accounts, PixivNovelManager novels,
                                  PixivArchiveManager archive, PixivCollectionManager collections,
                                  @Value("${pixiv.max-series-chapters:500}") int maxSeriesChapters) {
        if (maxSeriesChapters < 1 || maxSeriesChapters > 5_000)
            throw new IllegalArgumentException("PIXIV_MAX_SERIES_CHAPTERS must be between 1 and 5000");
        this.accounts = accounts;
        this.novels = novels;
        this.archive = archive;
        this.collections = collections;
        this.maxSeriesChapters = maxSeriesChapters;
    }

    @Override public Selection selectAccount() { return new Selection(accounts.select()); }
    @Override public Selection tokenForAccount(long accountId) {
        return new Selection(accountId, accounts.token(accountId));
    }
    @Override public void rateLimited(long id) { accounts.rateLimited(id); }
    @Override public void expired(long id) { accounts.expired(id); }
    @Override public void fetching(long novelId) { novels.fetching(novelId); }
    @Override public int maxSeriesChapters() { return maxSeriesChapters; }
    @Override public void saveNovel(PixivCrawlActivity.Novel novel, String seriesTitle) { novels.save(novel, seriesTitle); }
    @Override public void packaging(List<PixivCrawlActivity.Novel> items) { novels.status(items, "PACKAGING"); }
    @Override public PixivArchiveManager.Result archive(List<PixivCrawlActivity.Novel> items, String seriesTitle,
                                                        Long collectionId, boolean split) {
        novels.status(items, "WAITING_KOMGA");
        String collectionName = collectionId == null ? null : collections.get(collectionId).getName();
        return archive.archive(items, seriesTitle, collectionName, split);
    }
    @Override public void removeMergedSeries(long seriesId, String splitPath) {
        archive.removeMergedSeries(seriesId, splitPath);
    }
    @Override public List<String> mergedSeriesPaths(long seriesId) { return novels.mergedSeriesPaths(seriesId); }
    @Override public List<PixivArchiveManager.Result> archiveSplit(List<PixivCrawlActivity.Novel> items,
                                                                    String seriesTitle, Long collectionId) {
        novels.status(items, "WAITING_KOMGA");
        String collectionName = collectionId == null ? null : collections.get(collectionId).getName();
        return archive.archiveSplit(items, seriesTitle, collectionName);
    }
    @Override public void imported(List<PixivCrawlActivity.Novel> items, String path, String bookId,
                                   Long collectionId, String komgaCollectionId) {
        if (collectionId != null) collections.recordImport(collectionId,
                items.stream().map(PixivCrawlActivity.Novel::novelId).toList(),
                items.get(0).seriesId(), bookId, path, komgaCollectionId);
        novels.imported(items, path, bookId);
    }
    @Override public void failed(long novelId, String error) { novels.failed(novelId, error); }
    @Override public void failedSeries(long seriesId) { novels.failedSeries(seriesId); }
}
