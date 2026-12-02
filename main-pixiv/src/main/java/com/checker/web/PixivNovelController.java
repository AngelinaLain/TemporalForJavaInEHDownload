package com.checker.web;

import com.checker.model.dataobject.PixivNovel;
import com.checker.manager.novel.PixivNovelManager.ImportEvent;
import com.checker.service.PixivNovelService;
import com.checker.shared.Result;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.model.dto.PixivSearchFilterRequest;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/pixiv/novels")
public class PixivNovelController {
    private final PixivNovelService service;
    public PixivNovelController(PixivNovelService service) { this.service = service; }
    @GetMapping public Result<List<PixivNovel>> list(@RequestParam(defaultValue = "50") int limit) {
        return Result.success(service.list(limit));
    }
    @GetMapping("/gallery") public Result<List<PixivNovel>> gallery(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "50") int size,
            @RequestParam(defaultValue = "") String keyword) {
        return Result.success(service.gallery(page, size, keyword));
    }
    @GetMapping("/{id}/events") public Result<List<ImportEvent>> events(@PathVariable long id) {
        return Result.success(service.events(id));
    }
    @GetMapping("/{id}") public Result<PixivNovel> get(@PathVariable long id) {
        PixivNovel novel = service.get(id);
        return novel == null ? Result.error(404, "Novel not found") : Result.success(novel);
    }
    @GetMapping("/lookup/novel/{id}") public Result<PixivCrawlActivity.Novel> lookupNovel(@PathVariable long id) {
        return Result.success(service.lookupNovel(id));
    }
    @GetMapping("/lookup/series/{id}") public Result<PixivCrawlActivity.SeriesResult> lookupSeries(
            @PathVariable long id, @RequestParam(required = false) Integer lastOrder) {
        return Result.success(service.lookupSeries(id, lastOrder));
    }
    @GetMapping("/search") public Result<PixivCrawlActivity.SearchResult> search(
            @RequestParam String keyword, @RequestParam(defaultValue = "partial_match_for_tags") String searchTarget,
            @RequestParam(defaultValue = "date_desc") String sort, @RequestParam(defaultValue = "0") int offset) {
        return Result.success(service.search(new PixivSearchFilterRequest(keyword, List.of(), "", "",
                searchTarget, sort, offset)));
    }
    @PostMapping("/search") public Result<PixivCrawlActivity.SearchResult> searchFiltered(
            @RequestBody PixivSearchFilterRequest filter) {
        return Result.success(service.search(filter));
    }
    @PostMapping("/{id}/import") public Result<Map<String, String>> importNovel(
            @PathVariable long id, @RequestParam(required = false) Long seriesId,
            @RequestParam(required = false) Long collectionId,
            @RequestParam(defaultValue = "MERGED") String seriesImportMode) {
        return Result.success(Map.of("workflowId", service.importNovel(id, seriesId, collectionId, seriesImportMode)));
    }
}
