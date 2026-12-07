package com.checker.service.activity;

import com.checker.dto.ArchiveDownloadInfo;
import com.checker.dto.GalleryPageFingerprint;
import com.checker.dto.GalleryScrapePage;
import com.checker.dto.SearchOptions;
import com.checker.entity.EhGalleriesEntity;
import com.checker.manager.source.ScraperManager;
import com.checker.shared.Constants;
import com.checker.temporal.activity.ScraperActivity;
import io.temporal.activity.Activity;
import io.temporal.spring.boot.ActivityImpl;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** Temporal 活动入口负责进度心跳，源站访问与页面解析由 Manager 完成。 */
@Component
@ActivityImpl(taskQueues = Constants.SCRAPER_TASK_QUEUE)
public class ScraperActivityImpl implements ScraperActivity {
    private final ScraperManager scraper;

    /**
     * 注入抓取管理器。
     *
     * @param scraper 抓取管理器
     */
    public ScraperActivityImpl(ScraperManager scraper) {
        this.scraper = scraper;
    }

    /**
     * 抓取检索列表中的画廊条目，并上报进度心跳。
     *
     * @param searchOptions 搜索条件
     * @return 画廊条目列表
     */
    @Override
    public List<EhGalleriesEntity> scrapeGalleries(SearchOptions searchOptions) {
        return scraper.scrapeGalleries(searchOptions, ScraperActivityImpl::heartbeat);
    }

    /**
     * 抓取指定页的画廊列表页。
     *
     * @param searchOptions 搜索条件
     * @param currentUrl    当前分页地址
     * @param pageNo        页码
     * @return 分页抓取结果
     */
    @Override
    public GalleryScrapePage scrapeGalleryPage(SearchOptions searchOptions, String currentUrl, int pageNo) {
        return scraper.scrapeGalleryPage(searchOptions, currentUrl, pageNo, ScraperActivityImpl::heartbeat);
    }

    /**
     * 按给定的画廊地址列表逐条抓取。
     *
     * @param galleryUrls 画廊详情页地址列表
     * @return 画廊条目列表
     */
    @Override
    public List<EhGalleriesEntity> scrapeGalleriesByUrls(List<String> galleryUrls) {
        return scraper.scrapeGalleriesByUrls(galleryUrls);
    }

    /**
     * 提取画廊归档的临时下载直链。
     *
     * @param gid   画廊 GID
     * @param token 画廊 URL 中的访问 token
     * @return 归档下载信息，含临时直链
     */
    @Override
    public ArchiveDownloadInfo extractDownloadUrl(Long gid, String token) {
        return scraper.extractDownloadUrl(gid, token, ScraperActivityImpl::heartbeat);
    }

    /**
     * 分析画廊预览图的页面指纹，供去重比较使用。
     *
     * @param galleries 待分析的画廊条目
     * @return 画廊 GID 到各页指纹列表的映射
     */
    @Override
    public Map<Long, List<GalleryPageFingerprint>> analyzeGalleryPreviews(List<EhGalleriesEntity> galleries) {
        return scraper.analyzeGalleryPreviews(galleries, ScraperActivityImpl::heartbeat);
    }

    private static void heartbeat(Object progress) {
        Activity.getExecutionContext().heartbeat(progress);
    }
}
