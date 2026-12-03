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

@RestController
@RequestMapping("/api/pixiv/traffic-settings")
public class PixivTrafficSettingsController {
    private final PixivTrafficSettingsService service;

    public PixivTrafficSettingsController(PixivTrafficSettingsService service) {
        this.service = service;
    }

    @GetMapping public Result<PixivTrafficSettings> get() { return Result.success(service.get()); }
    @PutMapping public Result<PixivTrafficSettings> update(@Valid @RequestBody PixivTrafficSettings settings) {
        return Result.success(service.update(settings));
    }
}
