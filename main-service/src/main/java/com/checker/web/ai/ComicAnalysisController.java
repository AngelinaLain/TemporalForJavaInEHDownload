package com.checker.web.ai;

import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.service.content.ComicArchive;
import com.checker.service.content.ComicPages;
import com.checker.service.content.ComicTaskQueries;
import com.checker.shared.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 查询分析证据、修正页面及预览原图。 */
@RestController
@RequestMapping("/api/comic-content")
@RequiredArgsConstructor
public class ComicAnalysisController extends ComicController {
    private final ComicPages pages;
    private final ComicArchive archive;
    private final EhGalleriesMapper galleries;
    private final ComicTaskQueries tasks;

    @GetMapping("/{gid}/runs/{run}")
    public Result<?> overview(@PathVariable("gid") long gid,@PathVariable("run") String run) {
        return Result.success(pages.overview(gid,run));
    }

    @GetMapping("/{gid}/runs/{run}/pages/{page}")
    public Result<?> detail(@PathVariable("gid") long gid,@PathVariable("run") String run,@PathVariable("page") int page) {
        return Result.success(pages.detail(gid,run,page));
    }

    @PostMapping("/{gid}/corrections")
    public Result<Integer> correct(@PathVariable("gid") long gid,@RequestBody ComicPages.Correction request) {
        return Result.success(pages.correct(gid,request));
    }

    @GetMapping("/{gid}/preview/{page}")
    public ResponseEntity<byte[]> preview(@PathVariable("gid") long gid,@PathVariable("page") int page) throws Exception {
        if (page < 1 || !tasks.hasPage(gid, page))
            return ResponseEntity.notFound().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
                .body(archive.preview(galleries.selectById(gid),page));
    }
}
