package com.checker.web;

import com.checker.service.PixivProxySettingsService;
import com.checker.service.PixivProxySettingsService.ProxyUpdate;
import com.checker.service.PixivProxySettingsService.ProxyView;
import com.checker.shared.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Administrator-only shared proxy configuration. */
@RestController
@RequestMapping("/api/pixiv/proxy-settings")
public class PixivProxySettingsController {
    private final PixivProxySettingsService service;

    public PixivProxySettingsController(PixivProxySettingsService service) {
        this.service = service;
    }

    @GetMapping public Result<ProxyView> get() { return Result.success(service.get()); }

    @PutMapping public Result<ProxyView> update(@RequestBody ProxyUpdate request) {
        return Result.success(service.update(request));
    }
}
