package com.checker.service;

import com.checker.manager.novel.PixivNovelManager;
import com.checker.model.dataobject.PixivNovel;
import com.checker.service.workflow.PixivImportWorkflow;
import com.checker.service.workflow.PixivLookupWorkflow;
import com.checker.common.temporal.pixiv.PixivCrawlActivity;
import com.checker.common.temporal.pixiv.PixivTasks;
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
    public PixivNovelService(PixivNovelManager novels, WorkflowClient workflows) {
        this.novels = novels; this.workflows = workflows;
    }
    public List<PixivNovel> list(int limit) { return novels.list(limit); }
    public PixivNovel get(long id) { return novels.get(id); }
    public PixivCrawlActivity.SearchResult search(String keyword, String target, String sort, int offset) {
        if (keyword == null || keyword.isBlank() || keyword.length() > 200 || offset < 0)
            throw new IllegalArgumentException("Invalid search parameters");
        if (!List.of("partial_match_for_tags", "exact_match_for_tags", "text", "keyword").contains(target))
            throw new IllegalArgumentException("Invalid search target");
        if (!List.of("date_desc", "date_asc").contains(sort)) throw new IllegalArgumentException("Invalid sort order");
        PixivLookupWorkflow workflow = workflows.newWorkflowStub(PixivLookupWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        return workflow.search(keyword, target, sort, offset);
    }
    public String importNovel(long novelId, Long seriesId) {
        if (novelId <= 0 || (seriesId != null && seriesId <= 0)) throw new IllegalArgumentException("Invalid Pixiv ID");
        String id = seriesId == null ? "pixiv-novel-" + novelId : "pixiv-series-" + seriesId;
        PixivImportWorkflow workflow = workflows.newWorkflowStub(PixivImportWorkflow.class,
                WorkflowOptions.newBuilder().setWorkflowId(id).setTaskQueue(PixivTasks.JAVA_QUEUE).build());
        try {
            WorkflowExecution execution = WorkflowClient.start(workflow::importNovel, novelId, seriesId);
            return execution.getWorkflowId();
        } catch (WorkflowExecutionAlreadyStarted running) {
            return id;
        }
    }
}
