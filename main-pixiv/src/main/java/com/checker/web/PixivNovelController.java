package com.checker.web;

import com.checker.model.dataobject.PixivNovel;
import com.checker.service.PixivNovelService;
import com.checker.shared.Result;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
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
    @GetMapping("/{id}") public Result<PixivNovel> get(@PathVariable long id) {
        PixivNovel novel = service.get(id);
        return novel == null ? Result.error(404, "Novel not found") : Result.success(novel);
    }
    @GetMapping("/search") public Result<PixivCrawlActivity.SearchResult> search(
            @RequestParam String keyword, @RequestParam(defaultValue = "partial_match_for_tags") String searchTarget,
            @RequestParam(defaultValue = "date_desc") String sort, @RequestParam(defaultValue = "0") int offset) {
        return Result.success(service.search(keyword, searchTarget, sort, offset));
    }
    @PostMapping("/{id}/import") public Result<Map<String, String>> importNovel(
            @PathVariable long id, @RequestParam(required = false) Long seriesId) {
        return Result.success(Map.of("workflowId", service.importNovel(id, seriesId)));
    }
}
