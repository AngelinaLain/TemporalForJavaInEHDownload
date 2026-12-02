package com.checker.web;

import com.checker.service.PixivDashboardService;
import com.checker.shared.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/pixiv/dashboard")
public class PixivDashboardController {
    private final PixivDashboardService service;

    public PixivDashboardController(PixivDashboardService service) { this.service = service; }

    @GetMapping
    public Result<PixivDashboardService.Summary> summary() { return Result.success(service.summary()); }
}
