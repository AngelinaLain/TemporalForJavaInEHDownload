package com.checker.web;

import com.checker.model.dataobject.PixivSubscription;
import com.checker.model.dataobject.PixivSubscriptionItem;
import com.checker.model.dto.PixivSubscriptionRequest;
import com.checker.service.PixivSubscriptionService;
import com.checker.shared.Result;
import org.springframework.web.bind.annotation.*;
import java.util.List;

/**
 * Pixiv 订阅接口，提供订阅维护、明细查询与手动触发检查。
 */
@RestController
@RequestMapping("/api/pixiv/subscriptions")
public class PixivSubscriptionController {
    private final PixivSubscriptionService service;
    /**
     * 构造订阅接口。
     *
     * @param service 订阅服务
     */
    public PixivSubscriptionController(PixivSubscriptionService service) { this.service = service; }
    /**
     * 查询订阅列表。
     *
     * @return 订阅列表
     */
    @GetMapping public Result<List<PixivSubscription>> list() { return Result.success(service.list()); }
    /**
     * 新增订阅。
     *
     * @param request 订阅请求
     * @return 订阅实体
     */
    @PostMapping public Result<PixivSubscription> create(@RequestBody PixivSubscriptionRequest request) {
        return Result.success(service.create(request));
    }
    /**
     * 更新订阅。
     *
     * @param id      订阅主键
     * @param request 订阅请求
     * @return 订阅实体
     */
    @PutMapping("/{id}") public Result<PixivSubscription> update(@PathVariable long id,
            @RequestBody PixivSubscriptionRequest request) { return Result.success(service.update(id, request)); }
    /**
     * 删除订阅。
     *
     * @param id 订阅主键
     * @return 空结果
     */
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable long id) {
        service.delete(id); return Result.success();
    }
    /**
     * 查询订阅下的作品明细。
     *
     * @param id 订阅主键
     * @return 订阅明细列表
     */
    @GetMapping("/{id}/items") public Result<List<PixivSubscriptionItem>> items(@PathVariable long id) {
        return Result.success(service.items(id));
    }
    /**
     * 立即触发一次订阅检查。
     *
     * @param id 订阅主键
     * @return 空结果
     */
    @PostMapping("/{id}/poll") public Result<Void> poll(@PathVariable long id) {
        service.pollNow(id); return Result.success();
    }
}
