package com.checker.service.activity;

import com.checker.manager.account.PixivAccountManager;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.List;

/**
 * 导入流程所需的本地活动集合，负责账号选择、状态流转与归档落库。
 */
@ActivityInterface
public interface PixivLocalActivity {
    /**
     * 从账号池中挑选一个可用账号。
     *
     * @return 账号选择结果
     */
    @ActivityMethod Selection selectAccount();
    /**
     * 读取指定账号的 refresh token。
     *
     * @param accountId 账号主键
     * @return 账号选择结果
     */
    @ActivityMethod Selection tokenForAccount(long accountId);
    /**
     * 记录账号触发限流。
     *
     * @param accountId 账号主键
     */
    @ActivityMethod void rateLimited(long accountId);
    /**
     * 将账号标记为 token 失效。
     *
     * @param accountId 账号主键
     */
    @ActivityMethod void expired(long accountId);
    /**
     * 标记作品进入抓取状态。
     *
     * @param novelId 作品 ID
     */
    @ActivityMethod void fetching(long novelId);
    /**
     * 读取系列导入允许的最大章节数。
     *
     * @return 章节数上限
     */
    @ActivityMethod int maxSeriesChapters();
    /**
     * 保存作品元数据。
     *
     * @param novel       作品元数据
     * @param seriesTitle 系列标题，可为空
     */
    @ActivityMethod void saveNovel(PixivCrawlActivity.Novel novel, String seriesTitle);
    /**
     * 标记作品进入打包状态。
     *
     * @param novels 待打包的作品列表
     */
    @ActivityMethod void packaging(List<PixivCrawlActivity.Novel> novels);
    /**
     * 打包并归档到 Komga。
     *
     * @param novels       待归档的作品列表
     * @param seriesTitle  系列标题，可为空
     * @param collectionId 目标收藏夹主键，可为空
     * @param split        是否按章节拆分归档
     * @return 归档结果
     */
    @ActivityMethod com.checker.manager.archive.PixivArchiveManager.Result archive(
            List<PixivCrawlActivity.Novel> novels, String seriesTitle, Long collectionId, boolean split);
    /**
     * 清理合并导入前遗留的系列归档。
     *
     * @param seriesId  系列 ID
     * @param splitPath 拆分模式的归档路径
     */
    @ActivityMethod void removeMergedSeries(long seriesId, String splitPath);
    /**
     * 查询系列已合并的归档路径。
     *
     * @param seriesId 系列 ID
     * @return 归档路径列表
     */
    @ActivityMethod List<String> mergedSeriesPaths(long seriesId);

    record MergedChapter(long novelId, String path) { }
    @ActivityMethod List<MergedChapter> mergedChapters(long seriesId);
    /**
     * 按章节拆分打包并归档到 Komga。
     *
     * @param novels       待归档的作品列表
     * @param seriesTitle  系列标题，可为空
     * @param collectionId 目标收藏夹主键，可为空
     * @return 每个章节的归档结果
     */
    @ActivityMethod List<com.checker.manager.archive.PixivArchiveManager.Result> archiveSplit(
            List<PixivCrawlActivity.Novel> novels, String seriesTitle, Long collectionId);
    /**
     * 记录作品导入成功。
     *
     * @param novels            已导入的作品列表
     * @param path              归档文件路径
     * @param bookId            Komga 图书 ID
     * @param collectionId      收藏夹主键，可为空
     * @param komgaCollectionId Komga 收藏夹 ID，可为空
     */
    @ActivityMethod void imported(List<PixivCrawlActivity.Novel> novels, String path, String bookId,
                                  Long collectionId, String komgaCollectionId);
    /**
     * 记录单篇导入失败。
     *
     * @param novelId 作品 ID
     * @param message 失败原因
     */
    @ActivityMethod void failed(long novelId, String message);
    /** 与失败状态一起保存原始导入参数，供手动重试。 */
    @ActivityMethod void recordImportFailure(long novelId, Long seriesId, Long collectionId, String mode, String message);
    /**
     * 记录系列导入失败。
     *
     * @param seriesId 系列 ID
     */
    @ActivityMethod void failedSeries(long seriesId);

    /**
     * 可用账号的选择结果。
     *
     * @param accountId    账号主键
     * @param refreshToken 账号的 refresh token
     */
    record Selection(long accountId, String refreshToken) {
        /**
         * 由账号管理器的选择结果构造。
         *
         * @param source 账号管理器的选择结果
         */
        public Selection(PixivAccountManager.Selection source) { this(source.accountId(), source.refreshToken()); }
    }
}
