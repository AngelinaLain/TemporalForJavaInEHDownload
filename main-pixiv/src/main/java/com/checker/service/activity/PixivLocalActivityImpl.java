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

/**
 * 本地活动实现，将工作流的状态流转委托给各管理器。
 */
@Component
@ActivityImpl(taskQueues = PixivTasks.JAVA_QUEUE)
public class PixivLocalActivityImpl implements PixivLocalActivity {
    private final PixivAccountManager accounts;
    private final PixivNovelManager novels;
    private final PixivArchiveManager archive;
    private final PixivCollectionManager collections;
    /** 系列导入允许的最大章节数。 */
    private final int maxSeriesChapters;

    /**
     * 构造本地活动实现并校验系列章节数上限。
     *
     * @param accounts          账号管理器
     * @param novels            作品管理器
     * @param archive           归档管理器
     * @param collections       收藏夹管理器
     * @param maxSeriesChapters 系列导入允许的最大章节数
     * @throws IllegalArgumentException 章节数上限不在 1 到 5000 之间时抛出
     */
    public PixivLocalActivityImpl(PixivAccountManager accounts, PixivNovelManager novels,
                                  PixivArchiveManager archive, PixivCollectionManager collections,
                                  @Value("${pixiv.max-series-chapters:500}") int maxSeriesChapters) {
        if (maxSeriesChapters < 1 || maxSeriesChapters > 5_000)
            throw new IllegalArgumentException("PIXIV_MAX_SERIES_CHAPTERS 必须在 1-5000 之间");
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
        // 旧工作流还会传入拆分文件路径请求扫描目录。仅允许删除确切合并本，且不能仍有章节引用。
        String filename = splitPath.substring(splitPath.lastIndexOf('/') + 1);
        if (!filename.startsWith("[pixiv-s" + seriesId + "]") || !filename.endsWith(".epub")) return;
        if (!novels.mergedChapters(seriesId).isEmpty()) return;
        archive.removeMergedSeries(seriesId, splitPath);
    }
    @Override public List<String> mergedSeriesPaths(long seriesId) { return novels.mergedSeriesPaths(seriesId); }
    @Override public List<MergedChapter> mergedChapters(long seriesId) {
        return novels.mergedChapters(seriesId).stream()
                .map(row -> new MergedChapter(row.getNovelId(), row.getArchivePath())).toList();
    }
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
    @Override public void recordImportFailure(long novelId, Long seriesId, Long collectionId, String mode, String message) {
        novels.recordImportFailure(novelId, seriesId, collectionId, mode, message);
    }
    @Override public void failedSeries(long seriesId) { novels.failedSeries(seriesId); }
}
