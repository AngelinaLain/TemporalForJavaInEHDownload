package com.checker.service.activity.workflow;

import com.checker.config.workflow.EhWorkflowConfig;
import com.checker.model.dto.workflow.WorkflowSettings;

/** 从当前配置生成一次工作流参数快照，运行中的工作流继续使用原有快照。 */
public final class WorkflowSettingsFactory {
    private WorkflowSettingsFactory() {}

    public static WorkflowSettings snapshot(EhWorkflowConfig workflowConfig) {
        return WorkflowSettings.builder()
                .maxConcurrency(workflowConfig.getMaxConcurrency())
                .komgaImportMaxRetries(workflowConfig.getKomgaImportMaxRetries())
                .komgaImportPollIntervalSeconds(workflowConfig.getKomgaImportPollIntervalSeconds())
                .downloadPollIntervalMinutes(workflowConfig.getDownloadPollIntervalMinutes())
                .downloadCooldownSeconds(workflowConfig.getDownloadCooldownSeconds())
                .downloadMode(workflowConfig.getDownloadMode())
                .build();
    }
}
