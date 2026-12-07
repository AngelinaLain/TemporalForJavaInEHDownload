package com.checker.web;

import com.checker.model.dataobject.PixivCollection;
import com.checker.model.dataobject.PixivNovel;
import com.checker.model.dto.PixivCollectionRequest;
import com.checker.service.PixivCollectionService;
import com.checker.shared.Result;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;

/**
 * Pixiv 收藏夹接口，提供收藏夹维护与作品归类。
 */
@RestController
@RequestMapping("/api/pixiv/collections")
public class PixivCollectionController {
    private final PixivCollectionService service;
    /**
     * 构造收藏夹接口。
     *
     * @param service 收藏夹服务
     */
    public PixivCollectionController(PixivCollectionService service) { this.service = service; }
    /**
     * 查询收藏夹列表，含作品计数。
     *
     * @return 收藏夹列表
     */
    @GetMapping public Result<List<PixivCollection>> list() { return Result.success(service.list()); }
    /**
     * 新增收藏夹。
     *
     * @param request 收藏夹请求
     * @return 收藏夹实体
     */
    @PostMapping public Result<PixivCollection> create(@Valid @RequestBody PixivCollectionRequest request) {
        return Result.success(service.create(request));
    }
    /**
     * 更新收藏夹。
     *
     * @param id      收藏夹主键
     * @param request 收藏夹请求
     * @return 收藏夹实体
     * @throws IOException 同步 Komga 收藏夹失败时抛出
     */
    @PutMapping("/{id}") public Result<PixivCollection> update(@PathVariable long id,
            @Valid @RequestBody PixivCollectionRequest request) throws IOException {
        return Result.success(service.update(id, request));
    }
    /**
     * 删除收藏夹。
     *
     * @param id 收藏夹主键
     * @return 空结果
     * @throws IOException 同步 Komga 收藏夹失败时抛出
     */
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable long id) throws IOException {
        service.delete(id); return Result.success();
    }
    /**
     * 查询收藏夹内的作品。
     *
     * @param id 收藏夹主键
     * @return 作品列表
     */
    @GetMapping("/{id}/books") public Result<List<PixivNovel>> books(@PathVariable long id) {
        return Result.success(service.books(id));
    }
    /**
     * 批量把作品加入收藏夹。
     *
     * @param id       收藏夹主键
     * @param novelIds 作品 ID 列表
     * @return 空结果
     * @throws IOException 同步 Komga 收藏夹失败时抛出
     */
    @PostMapping("/{id}/books") public Result<Void> addBooks(@PathVariable long id,
            @RequestBody List<Long> novelIds) throws IOException {
        service.addBooks(id, novelIds); return Result.success();
    }

    /** Replace the selected books' existing category with the target category. */
    @PutMapping("/{id}/books") public Result<Void> moveBooks(@PathVariable long id,
            @RequestBody List<Long> novelIds) throws IOException {
        service.moveBooks(id, novelIds); return Result.success();
    }
}
