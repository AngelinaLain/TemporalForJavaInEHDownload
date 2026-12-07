package com.checker.web.collection;

import com.checker.model.dataobject.collection.GalleryCollectionEntity;
import com.checker.model.dto.collection.GalleryCollectionItemRequest;
import com.checker.model.dto.collection.GalleryCollectionRequest;
import com.checker.model.vo.collection.GalleryCollectionCandidate;
import com.checker.model.vo.collection.GalleryCollectionSummary;
import com.checker.service.collection.GalleryCollectionService;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.checker.shared.Result;
import com.checker.service.komga.KomgaSeriesSyncService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 管理本地画廊合集、成员和推荐候选，并提供合集到 Komga 系列的同步入口。
 */
@RestController
@RequestMapping("/api/collections")
@Tag(name = "图库集合", description = "集合的维护、图库归类与推荐")
@PreAuthorize("hasRole('ADMIN')")
public class GalleryCollectionController {
    private final GalleryCollectionService service;
    private final KomgaSeriesSyncService seriesSyncService;

    /**
     * 注入合集服务与 Komga 系列同步服务。
     *
     * @param service          合集服务
     * @param seriesSyncService Komga 系列同步服务
     */
    public GalleryCollectionController(GalleryCollectionService service,
                                       KomgaSeriesSyncService seriesSyncService) {
        this.service = service;
        this.seriesSyncService = seriesSyncService;
    }

    /**
     * 返回合集名称、说明和成员数量，供列表与筛选控件使用。
     *
     * @return 合集摘要列表
     */
    @GetMapping
    public Result<List<GalleryCollectionSummary>> list() {
        return Result.success(service.listCollections());
    }

    /**
     * 新增一个本地合集。
     *
     * @param request 合集名称与说明
     * @return 新建的合集实体；名称为空或重复时返回 400 错误
     */
    @PostMapping
    public Result<GalleryCollectionEntity> create(@Valid @RequestBody GalleryCollectionRequest request) {
        return execute(() -> service.create(request));
    }

    /**
     * 修改合集名称及说明。
     *
     * @param id      合集 ID
     * @param request 新的名称与说明
     * @return 更新后的合集实体；合集不存在时返回 400 错误
     */
    @PutMapping("/{id}")
    public Result<GalleryCollectionEntity> update(@PathVariable long id,
                                                   @Valid @RequestBody GalleryCollectionRequest request) {
        return execute(() -> service.update(id, request));
    }

    /**
     * 删除本地合集，具体成员关系处理交给合集服务完成。
     *
     * @param id 合集 ID
     * @return 空响应
     */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable long id) {
        return execute(() -> {
            service.delete(id);
            return null;
        });
    }

    /**
     * 读取指定合集的画廊成员。
     *
     * @param id 合集 ID
     * @return 成员候选项列表
     */
    @GetMapping("/{id}/items")
    public Result<List<GalleryCollectionCandidate>> items(@PathVariable long id) {
        return execute(() -> service.listItems(id));
    }

    /**
     * 把用户选定的一批画廊加入合集，并记录归组来源。
     *
     * @param id      合集 ID
     * @param request 画廊 GID 列表与来源
     * @return 空响应
     */
    @PostMapping("/{id}/items")
    public Result<Void> addItems(@PathVariable long id,
                                 @Valid @RequestBody GalleryCollectionItemRequest request) {
        return execute(() -> {
            service.addItems(id, request.getGids(), request.getSource());
            return null;
        });
    }

    /**
     * 从指定合集中移除一个画廊成员。
     *
     * @param id  合集 ID
     * @param gid 画廊 GID
     * @return 空响应
     */
    @DeleteMapping("/{id}/items/{gid}")
    public Result<Void> removeItem(@PathVariable long id, @PathVariable long gid) {
        return execute(() -> {
            service.removeItem(id, gid);
            return null;
        });
    }

    /**
     * 根据合集已有成员寻找建议归入的画廊，并返回匹配理由。
     *
     * @param id    合集 ID
     * @param limit 候选数量上限
     * @return 带匹配理由的候选列表
     */
    @GetMapping("/{id}/suggestions")
    public Result<List<GalleryCollectionCandidate>> suggestions(@PathVariable long id,
                                                                 @RequestParam(defaultValue = "30") int limit) {
        return execute(() -> service.suggestions(id, limit));
    }

    /**
     * 搜索可加入合集的画廊，帮助用户手动选择成员。
     *
     * @param keyword 标题关键字，可为 null
     * @param scope   范围，仅支持 all 或 unassigned
     * @param limit   返回数量上限
     * @return 候选列表；scope 非法时返回 400 错误
     */
    @GetMapping("/gallery-search")
    public Result<List<GalleryCollectionCandidate>> gallerySearch(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "unassigned") String scope,
            @RequestParam(defaultValue = "30") int limit) {
        if (!List.of("all", "unassigned").contains(scope.toLowerCase())) {
            return Result.error(400, "scope 只支持 all 或 unassigned");
        }
        return Result.success(service.searchGalleries(keyword, scope, limit));
    }

    /**
     * 返回合集到 Komga 系列同步的进度。
     *
     * @return 同步进度数据
     */
    @GetMapping("/komga-series-sync/status")
    public Result<Map<String, Object>> komgaSeriesSyncStatus() {
        return Result.success(seriesSyncService.status());
    }

    /**
     * 启动后台系列同步，让物理归档与本地合集关系对齐。
     *
     * @return 启动结果；已有同步任务运行时返回 409 错误
     */
    @PostMapping("/komga-series-sync")
    public Result<Map<String, Object>> komgaSeriesSync() {
        try {
            return Result.success(seriesSyncService.start());
        } catch (IllegalStateException failure) {
            return Result.error(409, failure.getMessage());
        }
    }

    /**
     * 统一把合集操作中的输入校验错误转换为接口响应。
     */
    private <T> Result<T> execute(Action<T> action) {
        try {
            return Result.success(action.run());
        } catch (IllegalArgumentException e) {
            return Result.error(400, e.getMessage());
        }
    }

    /**
     * 可以被统一异常处理包装的合集操作，供 {@link #execute(Action)} 调用。
     *
     * @param <T> 操作返回值类型
     */
    @FunctionalInterface
    private interface Action<T> {
        /**
         * 执行实际操作。
         *
         * @return 操作结果
         */
        T run();
    }
}
