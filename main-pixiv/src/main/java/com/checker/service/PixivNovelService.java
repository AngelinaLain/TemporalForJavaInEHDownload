package com.checker.service;

import com.checker.manager.novel.PixivNovelManager;
import com.checker.manager.novel.PixivNovelManager.ImportEvent;
import com.checker.manager.novel.PixivNovelManager.ImportStatus;
import com.checker.manager.collection.PixivCollectionManager;
import com.checker.model.dataobject.PixivNovel;
import com.checker.service.workflow.PixivImportWorkflow;
import com.checker.service.workflow.PixivLookupWorkflow;
import com.checker.service.workflow.PixivNovelLookupWorkflow;
import com.checker.service.workflow.PixivSeriesLookupWorkflow;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
import com.checker.model.dto.PixivSearchFilterRequest;
import io.temporal.api.common.v1.WorkflowExecution;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowExecutionAlreadyStarted;
import org.springframework.stereotype.Service;
import java.util.List;

/**
 * Pixiv 作品服务，提供作品查询、站点检索与导入工作流触发。
 *
 * <p>检索与导入均通过 Temporal 工作流执行，避免在 Web 线程内直接访问 Pixiv。</p>
 */
@Service
public class PixivNovelService {
    private final PixivNovelManager novels;
    private final WorkflowClient workflows;
    private final PixivCollectionManager collections;
    private final PixivNovelLinks links;

    /**
     * 构造作品服务。
     *
     * @param novels     作品数据管理器
     * @param workflows  Temporal 工作流客户端
     * @param collections 收藏夹数据管理器
     * @param links      作品链接补全器
     */
    public PixivNovelService(PixivNovelManager novels, WorkflowClient workflows, PixivCollectionManager collections,
                             PixivNovelLinks links) {
        this.novels = novels; this.workflows = workflows; this.collections = collections; this.links = links;
    }

    /**
     * 查询最近更新的作品。
     *
     * @param limit 返回条数上限
     * @return 作品列表，附带 Pixiv 与 Komga 链接
     */
    public List<PixivNovel> list(int limit) { return links.addAll(novels.list(limit)); }

    /**
     * 分页查询作品库，并补充所属收藏夹名称。
     *
     * @param page    页码，从 1 开始
     * @param size    每页数量
     * @param keyword 标题关键词，为空时不过滤
     * @return 当前页作品列表
     */
    public List<PixivNovel> gallery(int page, int size, String keyword, String tag, String author, Long collectionId) {
        List<PixivNovel> rows = links.addAll(novels.gallery(page, size, keyword, tag, author, collectionId));
        var memberships = collections.memberships(rows.stream().map(PixivNovel::getNovelId).toList());
        rows.forEach(row -> row.setCollectionNames(memberships.getOrDefault(row.getNovelId(), List.of())));
        return rows;
    }
    /**
     * 查询作品的导入事件。
     *
     * @param id 作品主键
     * @return 导入事件列表
     */
    public List<ImportEvent> events(long id) { return novels.events(id); }

    /**
     * 查询单个作品详情。
     *
     * @param id 作品主键
     * @return 作品详情，附带 Pixiv 与 Komga 链接
     */
    public PixivNovel get(long id) { return links.add(novels.get(id)); }

    public void refreshMetadata(long id) {
        PixivNovel row = novels.get(id);
        if (row == null || !"IMPORTED".equals(row.getStatus())) throw new IllegalArgumentException("作品未入库");
        var metadata = lookupNovel(id);
        if (metadata == null || metadata.novelId() != id) throw new IllegalStateException("Pixiv 元数据不匹配");
        novels.refreshMetadata(metadata);
    }

    /** 查询当前搜索页中作品和系列的入库状态。 */
    public ImportStatus importStatus(List<Long> novelIds, List<Long> seriesIds) {
        if (novelIds == null || seriesIds == null || novelIds.size() > 200 || seriesIds.size() > 200
                || novelIds.stream().anyMatch(id -> id == null || id <= 0)
                || seriesIds.stream().anyMatch(id -> id == null || id <= 0))
            throw new IllegalArgumentException("Pixiv 状态查询参数非法");
        return novels.importStatus(novelIds.stream().distinct().toList(), seriesIds.stream().distinct().toList());
    }

    /**
     * 通过工作流查询 Pixiv 作品元数据。
     *
     * @param novelId Pixiv 作品 ID，必须大于 0
     * @return 作品元数据
     * @throws IllegalArgumentException 作品 ID 非正数时抛出
     */
    public PixivCrawlActivity.Novel lookupNovel(long novelId) {
        if (novelId <= 0) throw new IllegalArgumentException("Pixiv 作品 ID 非法");
        PixivNovelLookupWorkflow workflow = workflows.newWorkflowStub(PixivNovelLookupWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        return workflow.lookup(novelId);
    }
    /**
     * 通过工作流查询 Pixiv 系列的增量作品目录。
     *
     * @param seriesId  Pixiv 系列 ID，必须大于 0
     * @param lastOrder 上一页最后的系列序号，为空表示从头开始
     * @return 系列作品目录
     * @throws IllegalArgumentException 系列 ID 非正数或序号为负数时抛出
     */
    public PixivCrawlActivity.SeriesResult lookupSeries(long seriesId, Integer lastOrder) {
        if (seriesId <= 0 || (lastOrder != null && lastOrder < 0))
            throw new IllegalArgumentException("Pixiv 系列 ID 或游标非法");
        PixivSeriesLookupWorkflow workflow = workflows.newWorkflowStub(PixivSeriesLookupWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        return workflow.series(seriesId, lastOrder);
    }
    /**
     * 按关键词、标签或作者检索 Pixiv 作品。
     *
     * @param filter 检索条件，offset 从 0 开始
     * @return 检索结果
     * @throws IllegalArgumentException 检索条件为空、参数越界、搜索目标或排序方式非法时抛出
     */
    public PixivCrawlActivity.SearchResult search(PixivSearchFilterRequest filter) {
        String keyword = filter.keyword() == null ? "" : filter.keyword().trim();
        List<String> tags = filter.tags() == null ? List.of() : filter.tags().stream()
                .filter(tag -> tag != null && !tag.isBlank()).map(String::trim).distinct().toList();
        String authorId = filter.authorId() == null ? "" : filter.authorId().trim();
        String authorName = filter.authorName() == null ? "" : filter.authorName().trim();
        if (keyword.isBlank() && tags.isEmpty() && authorId.isBlank() && authorName.isBlank())
            throw new IllegalArgumentException("请输入关键词、标签或 Pixiv 作者");
        if (keyword.length() > 200 || tags.size() > 10 || tags.stream().anyMatch(tag -> tag.length() > 64)
                || authorName.length() > 255 || !authorId.matches("[0-9]{0,20}") || filter.offset() < 0)
            throw new IllegalArgumentException("搜索参数非法");
        String target = filter.searchTarget() == null ? "partial_match_for_tags" : filter.searchTarget();
        String sort = filter.sort() == null ? "date_desc" : filter.sort();
        if (!List.of("partial_match_for_tags", "exact_match_for_tags", "text", "keyword", "users").contains(target))
            throw new IllegalArgumentException("搜索目标非法");
        if (!List.of("date_desc", "date_asc").contains(sort)) throw new IllegalArgumentException("排序方式非法");
        if ("users".equals(target) && authorName.isBlank()) throw new IllegalArgumentException("请输入作者名");
        PixivLookupWorkflow workflow = workflows.newWorkflowStub(PixivLookupWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        return workflow.search(new PixivSearchFilterRequest(keyword, tags, authorId, authorName,
                target, sort, filter.offset(), filter.options() == null ? null : filter.options().checked()));
    }
    /**
     * 以默认 MERGED 模式导入作品或系列。
     *
     * @param novelId      Pixiv 作品 ID
     * @param seriesId     Pixiv 系列 ID，可为空
     * @param collectionId 目标收藏夹主键，可为空
     * @return 导入工作流 ID
     */
    public String importNovel(long novelId, Long seriesId, Long collectionId) {
        return importNovel(novelId, seriesId, collectionId, "MERGED");
    }

    /**
     * 触发作品或系列导入工作流。
     *
     * @param novelId          Pixiv 作品 ID，必须大于 0
     * @param seriesId         Pixiv 系列 ID，可为空，非空时必须大于 0
     * @param collectionId     目标收藏夹主键，可为空
     * @param seriesImportMode 系列导入模式，取值 MERGED 或 SPLIT
     * @return 导入工作流 ID，工作流已在运行时返回既有 ID
     * @throws IllegalArgumentException 作品或系列 ID 非法、导入模式非法、SPLIT 模式缺少系列 ID 时抛出
     */
    public String importNovel(long novelId, Long seriesId, Long collectionId, String seriesImportMode) {
        if (novelId <= 0 || (seriesId != null && seriesId <= 0)) throw new IllegalArgumentException("Pixiv ID 非法");
        if (!List.of("MERGED", "SPLIT").contains(seriesImportMode)) throw new IllegalArgumentException("系列导入模式非法");
        if (seriesId == null && "SPLIT".equals(seriesImportMode)) throw new IllegalArgumentException("SPLIT 模式必须指定系列 ID");
        if (collectionId != null) collections.get(collectionId);
        String id = seriesId == null ? "pixiv-novel-" + novelId :
                "pixiv-series-" + ("SPLIT".equals(seriesImportMode) ? "split-" : "") + seriesId;
        PixivImportWorkflow workflow = workflows.newWorkflowStub(PixivImportWorkflow.class,
                WorkflowOptions.newBuilder().setWorkflowId(id).setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        try {
            WorkflowExecution execution = WorkflowClient.start(workflow::importNovel, novelId, seriesId, collectionId, seriesImportMode);
            return execution.getWorkflowId();
        } catch (WorkflowExecutionAlreadyStarted running) {
            return id;
        }
    }
}
