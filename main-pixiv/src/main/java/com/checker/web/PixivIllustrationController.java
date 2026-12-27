package com.checker.web;

import com.checker.service.PixivIllustrationJobs;
import com.checker.shared.Result;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/pixiv/illustrations")
public class PixivIllustrationController {
    private final PixivIllustrationJobs jobs;

    public PixivIllustrationController(PixivIllustrationJobs jobs) { this.jobs = jobs; }

    @PostMapping
    public Result<String> start(@RequestBody PixivIllustrationJobs.Request request) {
        return Result.success(jobs.submit(request));
    }

    @PostMapping("/{id}/{action}")
    public Result<Void> control(@PathVariable String id, @PathVariable String action) {
        jobs.control(id, action);
        return Result.success();
    }

    @GetMapping
    public Result<PixivIllustrationJobs.Batch> report(@RequestParam(required = false) String id,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "false") boolean problems) {
        return Result.success(jobs.report(id, page, problems));
    }
}
