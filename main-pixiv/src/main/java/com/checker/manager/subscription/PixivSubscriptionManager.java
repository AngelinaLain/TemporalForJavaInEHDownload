package com.checker.manager.subscription;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.checker.dao.PixivSubscriptionItemMapper;
import com.checker.dao.PixivSubscriptionMapper;
import com.checker.model.dataobject.PixivSubscription;
import com.checker.model.dataobject.PixivSubscriptionItem;
import com.checker.model.dto.PixivSubscriptionRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import com.checker.common.temporal.pixiv.PixivCrawlActivity.SearchOptions;
import java.util.List;

/**
 * Pixiv 订阅管理器，维护订阅配置与订阅作品明细的处理状态。
 */
@Component
public class PixivSubscriptionManager {
    /** 订阅主表访问器。 */
    private final PixivSubscriptionMapper mapper;
    /** 订阅明细访问器。 */
    private final PixivSubscriptionItemMapper items;
    /** JSON 序列化器，用于标签字段。 */
    private final ObjectMapper json;
    /**
     * 构造订阅管理器。
     *
     * @param mapper 订阅主表访问器
     * @param items  订阅明细访问器
     * @param json   JSON 序列化器
     */
    public PixivSubscriptionManager(PixivSubscriptionMapper mapper, PixivSubscriptionItemMapper items, ObjectMapper json) {
        this.mapper = mapper; this.items = items; this.json = json;
    }
    /**
     * 列出全部订阅，按创建时间倒序。
     *
     * @return 订阅列表
     */
    public List<PixivSubscription> list() {
        return mapper.selectList(new LambdaQueryWrapper<PixivSubscription>().orderByDesc(PixivSubscription::getCreatedAt));
    }
    /**
     * 按 ID 查询订阅，不存在即报错。
     *
     * @param id 订阅 ID
     * @return 订阅实体
     * @throws IllegalArgumentException 订阅不存在时抛出
     */
    public PixivSubscription get(long id) {
        PixivSubscription value = mapper.selectById(id);
        if (value == null) throw new IllegalArgumentException("Pixiv 订阅不存在");
        return value;
    }
    /**
     * 新建或更新订阅，逐项校验名称、范围、检索条件、轮询参数与系列导入模式。
     *
     * @param id      订阅 ID，{@code null} 表示新建
     * @param request 订阅请求参数
     * @return 保存后的订阅实体
     * @throws IllegalArgumentException 名称、范围、检索条件、轮询间隔、页数上限、模式或标签非法时抛出
     */
    public PixivSubscription save(Long id, PixivSubscriptionRequest request) {
        if (request.name() == null || request.name().isBlank() || request.name().length() > 120)
            throw new IllegalArgumentException("订阅名称非法");
        String scope = request.scope() == null ? "SEARCH" : request.scope();
        if (!List.of("SEARCH", "SERIES").contains(scope)) throw new IllegalArgumentException("订阅范围非法");
        List<String> tags = request.tags() == null ? List.of() : request.tags().stream()
                .filter(t -> t != null && !t.isBlank()).map(String::trim).distinct().toList();
        String keyword = request.keyword() == null ? "" : request.keyword().trim();
        String authorId = request.authorId() == null ? "" : request.authorId().trim();
        String authorName = request.authorName() == null ? "" : request.authorName().trim();
        if (tags.size() > 10 || tags.stream().anyMatch(t -> t.length() > 64) || keyword.length() > 200
                || authorName.length() > 255 || !authorId.matches("[0-9]{0,20}"))
            throw new IllegalArgumentException("检索条件非法");
        if ("SEARCH".equals(scope) && keyword.isBlank() && tags.isEmpty() && authorId.isBlank() && authorName.isBlank())
            throw new IllegalArgumentException("检索订阅至少需要关键字、标签或作者之一");
        if ("SERIES".equals(scope) && (request.seriesId() == null || request.seriesId() <= 0))
            throw new IllegalArgumentException("系列 ID 不能为空");
        String target = request.searchTarget() == null ? "partial_match_for_tags" : request.searchTarget();
        if (!List.of("partial_match_for_tags", "exact_match_for_tags", "text", "keyword").contains(target))
            throw new IllegalArgumentException("检索目标非法");
        int interval = request.intervalMinutes() == null ? 60 : request.intervalMinutes();
        int pages = request.maxPages() == null ? 3 : request.maxPages();
        if (interval < 15 || interval > 10080 || pages < 1 || pages > 10)
            throw new IllegalArgumentException("轮询间隔或页数上限非法");
        String mode = request.initialMode() == null ? "NEW_ONLY" : request.initialMode();
        if (!List.of("NEW_ONLY", "CURRENT").contains(mode)) throw new IllegalArgumentException("首次扫描模式非法");
        String seriesMode = request.seriesImportMode() == null ? "MERGED" : request.seriesImportMode();
        if (!List.of("MERGED", "SPLIT").contains(seriesMode)) throw new IllegalArgumentException("系列导入模式非法");
        PixivSubscription value = id == null ? new PixivSubscription() : get(id);
        value.setName(request.name().trim()); value.setScope(scope); value.setKeyword(keyword);
        try {
            value.setTags(json.writeValueAsString(tags));
            value.setSearchOptions(request.options() == null ? null : json.writeValueAsString(request.options().checked()));
        }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("标签内容非法", e); }
        value.setAuthorId(authorId); value.setAuthorName(authorName); value.setSearchTarget(target);
        value.setSeriesId("SERIES".equals(scope) ? request.seriesId() : null);
        value.setSeriesTitle("SERIES".equals(scope) ? request.seriesTitle() : null);
        value.setIntervalMinutes(interval); value.setMaxPages(pages);
        value.setEnabled(request.enabled() == null || request.enabled());
        value.setAutoImport(request.autoImport() == null || request.autoImport());
        value.setInitialMode(mode); value.setSeriesImportMode(seriesMode); value.setCollectionId(request.collectionId());
        if (id == null) { value.setInitialScanDone(false); mapper.insert(value); }
        else mapper.updateById(value);
        return value;
    }
    public SearchOptions options(PixivSubscription sub) {
        if (sub.getSearchOptions() == null) return null;
        try { return json.readValue(sub.getSearchOptions(), SearchOptions.class); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("订阅筛选条件损坏", e); }
    }

    /**
     * 反序列化订阅的标签列表。
     *
     * @param subscription 订阅实体
     * @return 标签列表
     * @throws IllegalStateException 标签 JSON 损坏时抛出
     */
    public List<String> tags(PixivSubscription subscription) {
        try { return json.readValue(subscription.getTags(), new TypeReference<>() { }); }
        catch (JsonProcessingException e) { throw new IllegalStateException("订阅标签数据损坏", e); }
    }
    /**
     * 抢占一条到期的订阅，并标记为已认领。
     *
     * @return 被抢占的订阅，没有到期项时为 {@code null}
     */
    @Transactional
    public PixivSubscription claimDue() {
        PixivSubscription due = mapper.lockNextDue();
        if (due != null) mapper.claim(due.getId());
        return due;
    }
    /**
     * 标记订阅已被认领。
     *
     * @param id 订阅 ID
     */
    public void claim(long id) { mapper.claim(id); }
    /**
     * 标记订阅本轮执行成功。
     *
     * @param id 订阅 ID
     */
    public void success(long id) { mapper.succeeded(id); }
    /**
     * 记录订阅执行失败，错误文本截断到 1000 字符。
     *
     * @param id    订阅 ID
     * @param error 错误信息，可为 {@code null}
     */
    public void failure(long id, String error) {
        mapper.failed(id, error == null ? "Unknown failure" : error.substring(0, Math.min(1000, error.length())));
    }
    /**
     * 记录一条新发现的订阅作品，已存在则忽略。
     *
     * @param id       订阅 ID
     * @param novelId  Pixiv 作品 ID
     * @param seriesId 系列 ID，非系列作品为 {@code null}
     * @param title    作品标题，可为 {@code null}
     * @return 实际插入的行数
     */
    public int discover(long id, long novelId, Long seriesId, String title) {
        return items.insertIfAbsent(id, novelId, seriesId, title == null ? "" : title);
    }
    public boolean enqueue(long id, long novelId, Long seriesId, String title) {
        return items.enqueue(id, novelId, seriesId, title == null ? "" : title) > 0;
    }

    public List<Long> pendingSearch(long id, boolean includeCurrent) {
        return items.pendingSearch(id, includeCurrent);
    }

    public boolean claimImport(long id, long novelId) { return items.claimImport(id, novelId) > 0; }

    public void launchFailed(long id, long novelId) { items.launchFailed(id, novelId); }

    /**
     * 更新订阅作品的处理状态。
     *
     * @param id      订阅 ID
     * @param novelId Pixiv 作品 ID
     * @param status  目标状态
     */
    public void status(long id, long novelId, String status) { items.status(id, novelId, status); }
    /**
     * 按作品 ID 更新所有订阅内该作品的状态。
     *
     * @param novelId Pixiv 作品 ID
     * @param status  目标状态
     */
    public void statusByNovel(long novelId, String status) { items.statusByNovel(novelId, status); }
    /**
     * 按系列 ID 更新所有订阅内该系列作品的状态。
     *
     * @param seriesId 系列 ID
     * @param status   目标状态
     */
    public void statusBySeries(long seriesId, String status) { items.statusBySeries(seriesId, status); }
    /**
     * 列出订阅下的作品明细。
     *
     * @param id 订阅 ID
     * @return 订阅作品列表
     * @throws IllegalArgumentException 订阅不存在时抛出
     */
    public List<PixivSubscriptionItem> items(long id) { get(id); return items.list(id); }
    /**
     * 判断订阅是否还有待处理作品。
     *
     * @param id 订阅 ID
     * @return 存在待处理作品时为 {@code true}
     */
    public boolean hasPending(long id) { return items.pendingCount(id) > 0; }
    /**
     * 判断订阅是否有作品正在导入。
     *
     * @param id 订阅 ID
     * @return 存在导入中作品时为 {@code true}
     */
    public boolean isImporting(long id) { return items.importingCount(id) > 0; }
    /**
     * 删除订阅，明细由数据库级联清理。
     *
     * @param id 订阅 ID
     * @throws IllegalArgumentException 订阅不存在时抛出
     */
    public void delete(long id) { get(id); mapper.deleteById(id); }
}
