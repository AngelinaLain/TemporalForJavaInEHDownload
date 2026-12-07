package com.checker.web.rss;

import com.checker.config.rss.RssConfig;
import com.checker.model.dto.rss.RssSubscriptionRequest;
import com.checker.service.rss.RssSubscriptionService;
import com.checker.shared.Result;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * RSS 订阅管理接口：只接收参数、做基本校验并包装响应，订阅读写交由服务层完成。
 */
@RestController
@RequestMapping("/api/rss/subscriptions")
@PreAuthorize("hasRole('ADMIN')")
public class RssSubscriptionController {

    private final RssSubscriptionService subscriptionService;
    private final RssConfig config;

    /**
     * 注入订阅服务与 RSS 总开关配置。
     *
     * @param subscriptionService 订阅业务服务
     * @param config              RSS 运行配置
     */
    public RssSubscriptionController(RssSubscriptionService subscriptionService, RssConfig config) {
        this.subscriptionService = subscriptionService;
        this.config = config;
    }

    /**
     * 查询全部订阅，并附带 RSS 功能的全局开关状态。
     *
     * @return 含订阅列表与开关状态的统一响应
     */
    @GetMapping
    public Result<?> list() {
        return Result.success(Map.of("records", subscriptionService.list(), "enabled", config.isEnabled()));
    }

    /**
     * 新建订阅。
     *
     * @param request 订阅请求体，包含地址、站点与抓取选项
     * @return 含新建订阅 ID 的统一响应
     */
    @PostMapping
    public Result<?> create(@RequestBody RssSubscriptionRequest request) {
        return Result.success(Map.of("id", subscriptionService.create(request)));
    }

    /**
     * 更新指定订阅的配置。
     *
     * @param id      订阅 ID
     * @param request 订阅请求体
     * @return 含订阅 ID 的统一响应
     */
    @PutMapping("/{id}")
    public Result<?> update(@PathVariable String id, @RequestBody RssSubscriptionRequest request) {
        return Result.success(Map.of("id", subscriptionService.update(id, request)));
    }

    /**
     * 删除指定订阅。
     *
     * @param id 订阅 ID
     * @return 成功响应
     */
    @DeleteMapping("/{id}")
    public Result<?> delete(@PathVariable String id) {
        subscriptionService.delete(id);
        return Result.success();
    }

    /**
     * 启用或停用指定订阅。
     *
     * @param id      订阅 ID
     * @param request 含 enabled 字段的请求体，true 表示启用
     * @return 成功响应
     */
    @PostMapping("/{id}/enabled")
    public Result<?> enable(@PathVariable String id, @RequestBody Map<String, Boolean> request) {
        subscriptionService.enable(id, Boolean.TRUE.equals(request.get("enabled")));
        return Result.success();
    }

    /**
     * 立即触发一次订阅抓取。
     *
     * @param id 订阅 ID
     * @return 成功响应
     */
    @PostMapping("/{id}/poll")
    public Result<?> poll(@PathVariable String id) {
        subscriptionService.poll(id);
        return Result.success();
    }

    /**
     * 重试指定订阅中失败的条目。
     *
     * @param id 订阅 ID
     * @return 成功响应
     */
    @PostMapping("/{id}/retry")
    public Result<?> retry(@PathVariable String id) {
        subscriptionService.retry(id);
        return Result.success();
    }

    /**
     * 分页查询指定订阅已抓取的条目。
     *
     * @param id   订阅 ID
     * @param page 页码，从 1 开始
     * @param size 每页数量
     * @return 分页条目数据
     */
    @GetMapping("/{id}/items")
    public Result<?> items(@PathVariable String id,
                           @RequestParam(defaultValue = "1") int page,
                           @RequestParam(defaultValue = "25") int size) {
        return Result.success(subscriptionService.items(id, page, size));
    }

    /**
     * 查询指定订阅的历史执行记录。
     *
     * @param id 订阅 ID
     * @return 执行记录列表
     */
    @GetMapping("/{id}/runs")
    public Result<?> runs(@PathVariable String id) {
        return Result.success(subscriptionService.runs(id));
    }

    /**
     * 预校验订阅配置并试抓取，不落库。
     *
     * @param request 订阅请求体，先执行必填校验
     * @return 试抓取结果
     */
    @PostMapping("/preview")
    public Result<?> preview(@RequestBody RssSubscriptionRequest request) {
        request.validate();
        return Result.success(subscriptionService.preview(request));
    }

    /**
     * 把参数校验失败转换为 400 响应。
     *
     * @param e 参数异常
     * @return 400 错误响应，消息取自异常文本
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public Result<?> invalid(IllegalArgumentException e) {
        return Result.error(400, e.getMessage());
    }

    /**
     * 把运行状态异常转换为 503 响应。
     *
     * @param e 状态异常
     * @return 503 错误响应，消息取自异常文本
     */
    @ExceptionHandler(IllegalStateException.class)
    public Result<?> unavailable(IllegalStateException e) {
        return Result.error(503, e.getMessage());
    }
}
