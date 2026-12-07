package com.checker.web;

import com.checker.model.dto.PixivTrafficSettings;
import com.checker.service.PixivTrafficSettingsService;
import com.checker.shared.Result;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Pixiv 流量参数接口，提供请求频率与并发上限的读写。
 */
@RestController
@RequestMapping("/api/pixiv/traffic-settings")
public class PixivTrafficSettingsController {
    private final PixivTrafficSettingsService service;

    /**
     * 构造流量参数接口。
     *
     * @param service 流量参数服务
     */
    public PixivTrafficSettingsController(PixivTrafficSettingsService service) {
        this.service = service;
    }

    /**
     * 查询当前流量参数。
     *
     * @return 流量参数
     */
    @GetMapping public Result<PixivTrafficSettings> get() { return Result.success(service.get()); }
    /**
     * 更新流量参数。
     *
     * @param settings 流量参数
     * @return 更新后的流量参数
     */
    @PutMapping public Result<PixivTrafficSettings> update(@Valid @RequestBody PixivTrafficSettings settings) {
        return Result.success(service.update(settings));
    }
}
