package com.checker.web;

import com.checker.model.dataobject.PixivNovel;
import com.checker.manager.novel.PixivNovelManager.ImportEvent;
import com.checker.manager.novel.PixivNovelManager.ImportStatus;
import com.checker.service.PixivNovelService;
import com.checker.shared.Result;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.model.dto.PixivSearchFilterRequest;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

/**
 * Pixiv 作品接口，提供作品查询、检索与导入触发。
 */
@RestController
@RequestMapping("/api/pixiv/novels")
public class PixivNovelController {
    private final PixivNovelService service;
    /**
     * 构造作品接口。
     *
     * @param service 作品服务
     */
    public PixivNovelController(PixivNovelService service) { this.service = service; }
    /**
     * 按更新时间倒序查询作品。
     *
     * @param limit 返回条数上限
     * @return 作品列表
     */
    @GetMapping
    public Result<List<PixivNovel>> list(@RequestParam(defaultValue = "50") int limit) {
        return Result.success(service.list(limit));
    }
    @PostMapping("/{id}/refresh-metadata")
    public Result<Void> refresh(@PathVariable long id) {
        service.refreshMetadata(id);
        return Result.success();
    }

    /**
     * 分页查询画廊作品，支持标题、标签、作者和合集过滤。
     *
     * @param page    页码，从 1 开始
     * @param size    每页条数
     * @param keyword 关键词，可为空
     * @return 作品列表
     */
    @GetMapping("/gallery") public Result<List<PixivNovel>> gallery(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "50") int size,
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "") String tag,
            @RequestParam(defaultValue = "") String author,
            @RequestParam(required = false) Long collectionId) {
        return Result.success(service.gallery(page, size, keyword, tag, author, collectionId));
    }
    /**
     * 查询作品的导入事件流。
     *
     * @param id 作品 ID
     * @return 导入事件列表
     */
    @GetMapping("/{id}/events") public Result<List<ImportEvent>> events(@PathVariable long id) {
        return Result.success(service.events(id));
    }
    /**
     * 查询单篇作品。
     *
     * @param id 作品 ID
     * @return 作品实体，不存在时返回 404
     */
    @GetMapping("/{id}") public Result<PixivNovel> get(@PathVariable long id) {
        PixivNovel novel = service.get(id);
        return novel == null ? Result.error(404, "Novel not found") : Result.success(novel);
    }

    /** 批量查询检索结果的入库状态。 */
    @PostMapping("/import-status") public Result<ImportStatus> importStatus(@RequestBody ImportStatusRequest request) {
        return Result.success(service.importStatus(request.novelIds(), request.seriesIds()));
    }

    public record ImportStatusRequest(List<Long> novelIds, List<Long> seriesIds) { }
    /**
     * 按作品 ID 查询 Pixiv 元数据。
     *
     * @param id 作品 ID
     * @return 作品元数据
     */
    @GetMapping("/lookup/novel/{id}") public Result<PixivCrawlActivity.Novel> lookupNovel(@PathVariable long id) {
        return Result.success(service.lookupNovel(id));
    }
    /**
     * 查询系列下的章节。
     *
     * @param id        系列 ID
     * @param lastOrder 上一页最后一个章节序号，可为空
     * @return 系列章节结果
     */
    @GetMapping("/lookup/series/{id}") public Result<PixivCrawlActivity.SeriesResult> lookupSeries(
            @PathVariable long id, @RequestParam(required = false) Integer lastOrder) {
        return Result.success(service.lookupSeries(id, lastOrder));
    }
    /**
     * 按关键词检索作品。
     *
     * @param keyword      关键词
     * @param searchTarget 检索目标
     * @param sort         排序方式
     * @param offset       分页偏移
     * @return 检索结果
     */
    @GetMapping("/search") public Result<PixivCrawlActivity.SearchResult> search(
            @RequestParam String keyword, @RequestParam(defaultValue = "partial_match_for_tags") String searchTarget,
            @RequestParam(defaultValue = "date_desc") String sort, @RequestParam(defaultValue = "0") int offset) {
        return Result.success(service.search(new PixivSearchFilterRequest(keyword, List.of(), "", "",
                searchTarget, sort, offset)));
    }
    /**
     * 按完整检索条件检索作品。
     *
     * @param filter 检索条件
     * @return 检索结果
     */
    @PostMapping("/search") public Result<PixivCrawlActivity.SearchResult> searchFiltered(
            @RequestBody PixivSearchFilterRequest filter) {
        return Result.success(service.search(filter));
    }
    /**
     * 触发作品或系列导入，返回工作流 ID。
     *
     * @param id              作品 ID
     * @param seriesId        系列 ID，可为空
     * @param collectionId    收藏夹主键，可为空
     * @param seriesImportMode 系列导入模式，取值 MERGED 或 SPLIT
     * @return 工作流 ID
     */
    @PostMapping("/{id}/import") public Result<Map<String, String>> importNovel(
            @PathVariable long id, @RequestParam(required = false) Long seriesId,
            @RequestParam(required = false) Long collectionId,
            @RequestParam(defaultValue = "MERGED") String seriesImportMode) {
        return Result.success(Map.of("workflowId", service.importNovel(id, seriesId, collectionId, seriesImportMode)));
    }
}
