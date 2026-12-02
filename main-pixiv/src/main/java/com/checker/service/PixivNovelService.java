package com.checker.service;

import com.checker.manager.novel.PixivNovelManager;
import com.checker.manager.novel.PixivNovelManager.ImportEvent;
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

@Service
public class PixivNovelService {
    private final PixivNovelManager novels;
    private final WorkflowClient workflows;
    private final PixivCollectionManager collections;
    private final PixivNovelLinks links;
    public PixivNovelService(PixivNovelManager novels, WorkflowClient workflows, PixivCollectionManager collections,
                             PixivNovelLinks links) {
        this.novels = novels; this.workflows = workflows; this.collections = collections; this.links = links;
    }
    public List<PixivNovel> list(int limit) { return links.addAll(novels.list(limit)); }
    public List<PixivNovel> gallery(int page, int size, String keyword) {
        List<PixivNovel> rows = links.addAll(novels.gallery(page, size, keyword));
        var memberships = collections.memberships(rows.stream().map(PixivNovel::getNovelId).toList());
        rows.forEach(row -> row.setCollectionNames(memberships.getOrDefault(row.getNovelId(), List.of())));
        return rows;
    }
    public List<ImportEvent> events(long id) { return novels.events(id); }
    public PixivNovel get(long id) { return links.add(novels.get(id)); }
    public PixivCrawlActivity.Novel lookupNovel(long novelId) {
        if (novelId <= 0) throw new IllegalArgumentException("Invalid Pixiv novel ID");
        PixivNovelLookupWorkflow workflow = workflows.newWorkflowStub(PixivNovelLookupWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        return workflow.lookup(novelId);
    }
    public PixivCrawlActivity.SeriesResult lookupSeries(long seriesId, Integer lastOrder) {
        if (seriesId <= 0 || (lastOrder != null && lastOrder < 0))
            throw new IllegalArgumentException("Invalid Pixiv series ID or cursor");
        PixivSeriesLookupWorkflow workflow = workflows.newWorkflowStub(PixivSeriesLookupWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        return workflow.series(seriesId, lastOrder);
    }
    public PixivCrawlActivity.SearchResult search(PixivSearchFilterRequest filter) {
        String keyword = filter.keyword() == null ? "" : filter.keyword().trim();
        List<String> tags = filter.tags() == null ? List.of() : filter.tags().stream()
                .filter(tag -> tag != null && !tag.isBlank()).map(String::trim).distinct().toList();
        String authorId = filter.authorId() == null ? "" : filter.authorId().trim();
        String authorName = filter.authorName() == null ? "" : filter.authorName().trim();
        if (keyword.isBlank() && tags.isEmpty() && authorId.isBlank() && authorName.isBlank())
            throw new IllegalArgumentException("Enter a keyword, tag, or Pixiv author");
        if (keyword.length() > 200 || tags.size() > 10 || tags.stream().anyMatch(tag -> tag.length() > 64)
                || authorName.length() > 255 || !authorId.matches("[0-9]{0,20}") || filter.offset() < 0)
            throw new IllegalArgumentException("Invalid search parameters");
        String target = filter.searchTarget() == null ? "partial_match_for_tags" : filter.searchTarget();
        String sort = filter.sort() == null ? "date_desc" : filter.sort();
        if (!List.of("partial_match_for_tags", "exact_match_for_tags", "text", "keyword").contains(target))
            throw new IllegalArgumentException("Invalid search target");
        if (!List.of("date_desc", "date_asc").contains(sort)) throw new IllegalArgumentException("Invalid sort order");
        PixivLookupWorkflow workflow = workflows.newWorkflowStub(PixivLookupWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        return workflow.search(new PixivSearchFilterRequest(keyword, tags, authorId, authorName,
                target, sort, filter.offset()));
    }
    public String importNovel(long novelId, Long seriesId, Long collectionId) {
        return importNovel(novelId, seriesId, collectionId, "MERGED");
    }
    public String importNovel(long novelId, Long seriesId, Long collectionId, String seriesImportMode) {
        if (novelId <= 0 || (seriesId != null && seriesId <= 0)) throw new IllegalArgumentException("Invalid Pixiv ID");
        if (!List.of("MERGED", "SPLIT").contains(seriesImportMode)) throw new IllegalArgumentException("Invalid series import mode");
        if (seriesId == null && "SPLIT".equals(seriesImportMode)) throw new IllegalArgumentException("Split mode requires a series ID");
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
