package com.checker.web;

import com.checker.model.dataobject.PixivSubscription;
import com.checker.model.dataobject.PixivSubscriptionItem;
import com.checker.model.dto.PixivSubscriptionRequest;
import com.checker.service.PixivSubscriptionService;
import com.checker.shared.Result;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/pixiv/subscriptions")
public class PixivSubscriptionController {
    private final PixivSubscriptionService service;
    public PixivSubscriptionController(PixivSubscriptionService service) { this.service = service; }
    @GetMapping public Result<List<PixivSubscription>> list() { return Result.success(service.list()); }
    @PostMapping public Result<PixivSubscription> create(@RequestBody PixivSubscriptionRequest request) {
        return Result.success(service.create(request));
    }
    @PutMapping("/{id}") public Result<PixivSubscription> update(@PathVariable long id,
            @RequestBody PixivSubscriptionRequest request) { return Result.success(service.update(id, request)); }
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable long id) {
        service.delete(id); return Result.success();
    }
    @GetMapping("/{id}/items") public Result<List<PixivSubscriptionItem>> items(@PathVariable long id) {
        return Result.success(service.items(id));
    }
    @PostMapping("/{id}/poll") public Result<Void> poll(@PathVariable long id) {
        service.pollNow(id); return Result.success();
    }
}
