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

    @GetMapping
    public Result<PixivIllustrationJobs.Batch> report(@RequestParam(required = false) String id,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "false") boolean problems) {
        return Result.success(jobs.report(id, page, problems));
    }
}
