package com.checker.web.network;

import com.checker.service.network.EhTrafficSettingsService;
import com.checker.service.network.EhTrafficSettingsService.RateSettings;
import com.checker.shared.Result;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Administrator settings for EH request rate and proxy cooldown. */
@RestController
@RequestMapping("/api/eh/traffic-settings")
@PreAuthorize("hasRole('ADMIN')")
public class EhTrafficSettingsController {
    private final EhTrafficSettingsService service;

    public EhTrafficSettingsController(EhTrafficSettingsService service) {
        this.service = service;
    }

    @GetMapping
    public Result<RateSettings> get() { return Result.success(service.get()); }

    @PutMapping
    public Result<RateSettings> update(@RequestBody RateSettings settings) {
        return Result.success(service.update(settings));
    }
}
