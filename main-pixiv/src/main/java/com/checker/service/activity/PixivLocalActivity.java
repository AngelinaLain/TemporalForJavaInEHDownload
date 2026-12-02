package com.checker.service.activity;

import com.checker.manager.account.PixivAccountManager;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.List;

@ActivityInterface
public interface PixivLocalActivity {
    @ActivityMethod Selection selectAccount();
    @ActivityMethod Selection tokenForAccount(long accountId);
    @ActivityMethod void rateLimited(long accountId);
    @ActivityMethod void expired(long accountId);
    @ActivityMethod void fetching(long novelId);
    @ActivityMethod int maxSeriesChapters();
    @ActivityMethod void saveNovel(PixivCrawlActivity.Novel novel, String seriesTitle);
    @ActivityMethod void packaging(List<PixivCrawlActivity.Novel> novels);
    @ActivityMethod com.checker.manager.archive.PixivArchiveManager.Result archive(
            List<PixivCrawlActivity.Novel> novels, String seriesTitle, Long collectionId, boolean split);
    @ActivityMethod void removeMergedSeries(long seriesId, String splitPath);
    @ActivityMethod List<String> mergedSeriesPaths(long seriesId);
    @ActivityMethod List<com.checker.manager.archive.PixivArchiveManager.Result> archiveSplit(
            List<PixivCrawlActivity.Novel> novels, String seriesTitle, Long collectionId);
    @ActivityMethod void imported(List<PixivCrawlActivity.Novel> novels, String path, String bookId,
                                  Long collectionId, String komgaCollectionId);
    @ActivityMethod void failed(long novelId, String message);
    @ActivityMethod void failedSeries(long seriesId);

    record Selection(long accountId, String refreshToken) {
        public Selection(PixivAccountManager.Selection source) { this(source.accountId(), source.refreshToken()); }
    }
}
