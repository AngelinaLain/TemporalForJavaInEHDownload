package com.checker.web;

import com.checker.model.dto.PixivAccountRequest;
import com.checker.model.dto.PixivOAuthStartRequest;
import com.checker.model.dto.PixivOAuthCompleteRequest;
import com.checker.model.vo.PixivAccountView;
import com.checker.model.vo.PixivOAuthStartView;
import com.checker.service.PixivAccountService;
import com.checker.shared.Result;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/pixiv/accounts")
public class PixivAccountController {
    private final PixivAccountService service;
    public PixivAccountController(PixivAccountService service) { this.service = service; }
    @GetMapping public Result<List<PixivAccountView>> list() { return Result.success(service.list()); }
    @PostMapping("/oauth/start") public Result<PixivOAuthStartView> startOAuth(
            @Valid @RequestBody PixivOAuthStartRequest request) {
        return Result.success(service.startOAuth(request));
    }
    @PostMapping("/oauth/complete") public Result<PixivAccountView> completeOAuth(
            @Valid @RequestBody PixivOAuthCompleteRequest request) {
        return Result.success(service.completeOAuth(request));
    }
    @PostMapping public Result<PixivAccountView> create(@Valid @RequestBody PixivAccountRequest request) {
        return Result.success(service.create(request));
    }
    @PutMapping("/{id}") public Result<PixivAccountView> update(@PathVariable long id,
            @Valid @RequestBody PixivAccountRequest request) { return Result.success(service.update(id, request)); }
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable long id) {
        service.delete(id); return Result.success();
    }
    @PostMapping("/{id}/verify") public Result<PixivAccountView> verify(@PathVariable long id) {
        return Result.success(service.verify(id));
    }
}
