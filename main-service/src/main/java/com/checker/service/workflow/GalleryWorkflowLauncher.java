package com.checker.service.workflow;

import com.checker.entity.EhGalleriesEntity;
import com.checker.model.dto.workflow.WorkflowSettings;
import com.checker.shared.Constants;
import io.temporal.api.common.v1.WorkflowExecution;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 统一启动单画廊工作流。各业务入口负责认领、生成工作流标识和失败补偿。 */
@Service
@RequiredArgsConstructor
public class GalleryWorkflowLauncher {
    private final WorkflowClient client;

    public WorkflowExecution start(String workflowId, EhGalleriesEntity gallery, boolean compensateOnly,
                                   WorkflowSettings settings) {
        SingleGalleryDownloadWorkflow workflow = client.newWorkflowStub(
                SingleGalleryDownloadWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(Constants.TASK_QUEUE)
                        .setWorkflowId(workflowId).build());
        return WorkflowClient.start(workflow::processSingleGallery, gallery, compensateOnly, settings);
    }
}
