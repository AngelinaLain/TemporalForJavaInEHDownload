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

/**
 * Pixiv 账号管理接口，提供账号增删改查、OAuth 授权与凭证校验。
 */
@RestController
@RequestMapping("/api/pixiv/accounts")
public class PixivAccountController {
    private final PixivAccountService service;
    /**
     * 构造账号管理接口。
     *
     * @param service 账号服务
     */
    public PixivAccountController(PixivAccountService service) { this.service = service; }
    /**
     * 查询全部账号。
     *
     * @return 账号视图列表
     */
    @GetMapping public Result<List<PixivAccountView>> list() { return Result.success(service.list()); }
    /**
     * 发起 OAuth 授权，返回授权链接与校验码。
     *
     * @param request 授权发起请求
     * @return 授权发起结果
     */
    @PostMapping("/oauth/start") public Result<PixivOAuthStartView> startOAuth(
            @Valid @RequestBody PixivOAuthStartRequest request) {
        return Result.success(service.startOAuth(request));
    }
    /**
     * 用授权码完成 OAuth 授权。
     *
     * @param request 授权完成请求
     * @return 账号视图
     */
    @PostMapping("/oauth/complete") public Result<PixivAccountView> completeOAuth(
            @Valid @RequestBody PixivOAuthCompleteRequest request) {
        return Result.success(service.completeOAuth(request));
    }
    /**
     * 新增账号。
     *
     * @param request 账号请求
     * @return 账号视图
     */
    @PostMapping public Result<PixivAccountView> create(@Valid @RequestBody PixivAccountRequest request) {
        return Result.success(service.create(request));
    }
    /**
     * 更新账号。
     *
     * @param id      账号主键
     * @param request 账号请求
     * @return 账号视图
     */
    @PutMapping("/{id}") public Result<PixivAccountView> update(@PathVariable long id,
            @Valid @RequestBody PixivAccountRequest request) { return Result.success(service.update(id, request)); }
    /**
     * 删除账号。
     *
     * @param id 账号主键
     * @return 空结果
     */
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable long id) {
        service.delete(id); return Result.success();
    }
    /**
     * 校验指定账号的 token 是否可用。
     *
     * @param id 账号主键
     * @return 账号视图
     */
    @PostMapping("/{id}/verify") public Result<PixivAccountView> verify(@PathVariable long id) {
        return Result.success(service.verify(id));
    }
}
