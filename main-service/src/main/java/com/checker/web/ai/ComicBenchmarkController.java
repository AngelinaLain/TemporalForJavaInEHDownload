package com.checker.web.ai;

import com.checker.service.content.ComicBenchmarks;
import com.checker.service.content.ComicComparison;
import com.checker.service.content.ComicTaskQueries;
import com.checker.shared.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientException;

/** 提交对照评测并管理评测结果。 */
@RestController
@RequestMapping("/api/comic-content")
@RequiredArgsConstructor
public class ComicBenchmarkController extends ComicController {
    private final ComicBenchmarks benchmarks;
    private final ComicTaskQueries tasks;

    @PostMapping("/runtime/compare")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> compare(@RequestBody ComicComparison.Request request) {
        if(tasks.analysisBusy()) return Result.error(409,"请在漫画分析队列空闲时对照评测");
        try { return Result.success(benchmarks.single(request)); }
        catch(IllegalArgumentException invalid) { return Result.error(422,invalid.getMessage()); }
        catch(RestClientException down) { return Result.error(503,"评测不可用，请检查所选模型、内存和节点状态"); }
    }

    @PostMapping("/runtime/benchmarks")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> benchmark(@RequestBody ComicBenchmarks.Plan plan) {
        try { return Result.success(benchmarks.create(plan)); }
        catch(IllegalArgumentException invalid) { return Result.error(422,invalid.getMessage()); }
        catch(RestClientException unavailable) { return Result.error(503,"无法确认节点配置"); }
    }

    @GetMapping("/runtime/benchmarks")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> benchmarks(@RequestParam(value="offset",defaultValue="0") int offset) {
        return Result.success(benchmarks.list(offset));
    }

    @GetMapping("/runtime/benchmarks/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> results(@PathVariable("id") String id) {
        try { return Result.success(benchmarks.detail(id)); }
        catch(IllegalArgumentException invalid) { return Result.error(404,invalid.getMessage()); }
    }

    @PostMapping("/runtime/benchmarks/{id}/cancel")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> cancelBatch(@PathVariable("id") String id) {
        return Result.success(benchmarks.cancel(id));
    }

    @PostMapping("/runtime/benchmarks/{id}/review/{trial}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> reviewTrial(@PathVariable("id") String id,@PathVariable("trial") long trial,
                                 @RequestBody ComicBenchmarks.Review review) {
        return benchmarks.review(id,trial,review)?Result.success(true):Result.error(422,"请为已完成的结果评 1 至 5 星，备注限 1000 字");
    }
}
