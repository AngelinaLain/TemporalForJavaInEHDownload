package com.checker.web;

import com.checker.service.PixivDashboardService;
import com.checker.shared.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pixiv 仪表盘接口，提供首页统计汇总。
 */
@RestController
@RequestMapping("/api/pixiv/dashboard")
public class PixivDashboardController {
    private final PixivDashboardService service;

    /**
     * 构造仪表盘接口。
     *
     * @param service 仪表盘统计服务
     */
    public PixivDashboardController(PixivDashboardService service) { this.service = service; }

    /**
     * 查询首页统计汇总。
     *
     * @return 统计汇总
     */
    @GetMapping
    public Result<PixivDashboardService.Summary> summary() { return Result.success(service.summary()); }
}
