package com.checker.service.dedupe;

import com.checker.dao.dedupe.AiVisualReviewJobMapper;
import com.checker.dao.dedupe.AiVisualReviewResultMapper;
import com.checker.model.dataobject.dedupe.AiVisualReviewJobEntity;
import com.checker.model.dataobject.dedupe.AiVisualReviewResultEntity;
import com.checker.service.ai.AiConfigurationService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.checker.model.dataobject.ai.AiProviderConfigEntity;
import com.checker.model.dataobject.ai.AiUseCaseConfigEntity;
import com.checker.shared.Constants;
import com.checker.service.workflow.VisualReviewWorkflow;
import io.temporal.api.common.v1.WorkflowExecution;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import com.checker.dao.catalog.EhGalleriesMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.Date;

/**
 * 创建和跟踪两本画廊的视觉复核任务，把已确认的配置固定到任务并交给工作流执行。
 * */
@Service
public class AiVisualReviewJobService {
    private final AiVisualReviewJobMapper jobMapper;
    private final AiVisualReviewResultMapper resultMapper;
    private final EhGalleriesMapper galleriesMapper;
    private final AiConfigurationService configurationService;
    private final WorkflowClient workflowClient;

    /**
     * 注入复核任务映射器、结果映射器、画廊映射器、AI 配置服务与工作流客户端。
     *
     * @param jobMapper           AI 视觉复核任务映射器
     * @param resultMapper        AI 视觉复核结果映射器
     * @param galleriesMapper     画廊映射器
     * @param configurationService AI 配置服务
     * @param workflowClient      Temporal 工作流客户端
     */
    public AiVisualReviewJobService(AiVisualReviewJobMapper jobMapper,
                                    AiVisualReviewResultMapper resultMapper,
                                    EhGalleriesMapper galleriesMapper,
                                    AiConfigurationService configurationService,
                                    WorkflowClient workflowClient) {
        this.jobMapper = jobMapper;
        this.resultMapper = resultMapper;
        this.galleriesMapper = galleriesMapper;
        this.configurationService = configurationService;
        this.workflowClient = workflowClient;
    }

    /**
     * 检查两个画廊及模型配置，再保存本次复核所用的配置快照。
     *
     * @param firstGid 左侧画廊 GID
     * @param secondGid 右侧画廊 GID
     * @return 新建的复核任务
     * @throws IllegalArgumentException GID 非正或两侧相同时抛出
     * @throws IllegalStateException 前置条件（如模型配置或指纹）不满足时抛出
     * */
    @Transactional
    public AiVisualReviewJobEntity create(long firstGid, long secondGid) {
        if (firstGid <= 0 || secondGid <= 0 || firstGid == secondGid) {
            throw new IllegalArgumentException("请选择两个不同的有效 GID");
        }
        long left = Math.min(firstGid, secondGid);
        long right = Math.max(firstGid, secondGid);
        if (galleriesMapper.selectById(left) == null || galleriesMapper.selectById(right) == null) {
            throw new IllegalArgumentException("待复核画廊不存在");
        }
        AiUseCaseConfigEntity config = configurationService.requireUseCase(AiConfigurationService.VISUAL_REVIEW);
        if (!"EMBEDDING_ONLY".equals(config.getAnalysisMode())) {
            if (config.getProviderId() == null) throw new IllegalStateException("视觉复核尚未配置 LLM 供应商");
            AiProviderConfigEntity provider = configurationService.requireProvider(config.getProviderId());
            if (!Boolean.TRUE.equals(provider.getEnabled())) throw new IllegalStateException("所选 LLM 供应商已禁用");
            if (config.getModel() == null || config.getModel().isBlank()) throw new IllegalStateException("视觉复核尚未选择模型");
            if ("VISION_LLM".equals(config.getAnalysisMode())
                    && Boolean.TRUE.equals(config.getAllowImageTransmission())
                    && !Boolean.TRUE.equals(provider.getAllowVisualInput())) {
                throw new IllegalStateException("所选供应商未允许视觉输入");
            }
        }

        AiVisualReviewJobEntity job = new AiVisualReviewJobEntity();
        job.setId(UUID.randomUUID().toString());
        job.setLeftGid(left);
        job.setRightGid(right);
        job.setStatus("QUEUED");
        job.setAnalysisMode(config.getAnalysisMode());
        job.setProviderId(config.getProviderId());
        job.setModel(config.getModel());
        job.setPromptVersionId(config.getPromptVersionId());
        job.setAllowImageTransmission(Boolean.TRUE.equals(config.getAllowImageTransmission()));
        job.setIncludeMetadata(Boolean.TRUE.equals(config.getIncludeMetadata()));
        job.setSamplePageCount(config.getSamplePageCount());
        job.setAmbiguousMinSimilarity(config.getAmbiguousMinSimilarity());
        job.setHighSimilarity(config.getHighSimilarity());
        jobMapper.insert(job);
        return job;
    }

    /**
     * 优先复用同一对画廊尚未完成的任务，避免反复刷新审核页面时重复请求模型。
     *
     * @param firstGid 左侧画廊 GID
     * @param secondGid 右侧画廊 GID
     * @return 复用或新建的复核任务
     * */
    @Transactional
    public AiVisualReviewJobEntity createOrReuse(long firstGid, long secondGid) {
        long left = Math.min(firstGid, secondGid);
        long right = Math.max(firstGid, secondGid);
        AiVisualReviewJobEntity active = jobMapper.selectOne(new QueryWrapper<AiVisualReviewJobEntity>()
                .eq("left_gid", left).eq("right_gid", right)
                .in("status", "QUEUED", "RUNNING")
                .orderByDesc("created_at").last("LIMIT 1"));
        return active == null ? create(left, right) : active;
    }

    /**
     * 建立或复用复核任务后启动工作流，启动失败时记录失败状态。
     *
     * @param leftGid 左侧画廊 GID
     * @param rightGid 右侧画廊 GID
     * @return 已提交工作流的复核任务
     * */
    public AiVisualReviewJobEntity launch(long leftGid, long rightGid) {
        AiVisualReviewJobEntity job = createOrReuse(leftGid, rightGid);
        if (job.getWorkflowId() != null && !job.getWorkflowId().isBlank()) return job;
        try {
            String workflowId = "visual-review-" + job.getId();
            VisualReviewWorkflow workflow = workflowClient.newWorkflowStub(VisualReviewWorkflow.class,
                    WorkflowOptions.newBuilder().setTaskQueue(Constants.TASK_QUEUE).setWorkflowId(workflowId).build());
            WorkflowExecution execution = WorkflowClient.start(workflow::execute, job.getId());
            attachWorkflow(job.getId(), execution.getWorkflowId());
            job.setWorkflowId(execution.getWorkflowId());
            return job;
        } catch (RuntimeException exception) {
            markLaunchFailed(job.getId(), exception);
            throw exception;
        }
    }
    /**
     * 保存任务对应的工作流标识，便于查询和跟踪执行过程。
     *
     * @param jobId 复核任务 ID
     * @param workflowId 工作流 ID
     * */
    public void attachWorkflow(String jobId, String workflowId) {
        AiVisualReviewJobEntity job = require(jobId);
        job.setWorkflowId(workflowId);
        jobMapper.updateById(job);
    }

    /**
     * 把启动失败原因写回任务，避免任务一直停在等待状态。
     *
     * @param jobId 复核任务 ID
     * @param failure 启动失败的异常
     * */
    public void markLaunchFailed(String jobId, Throwable failure) {
        AiVisualReviewJobEntity job = require(jobId);
        job.setStatus("FAILED");
        String message = failure == null || failure.getMessage() == null
                ? "Temporal 工作流启动失败" : failure.getMessage();
        job.setLastError(message.length() <= 950 ? message : message.substring(0, 950));
        job.setFinishedAt(new Date());
        jobMapper.updateById(job);
    }

    /**
     * 读取指定复核任务，不存在时返回业务错误。
     *
     * @param jobId 复核任务 ID
     * @return 复核任务
     * @throws IllegalArgumentException 任务不存在时抛出
     * */
    public AiVisualReviewJobEntity require(String jobId) {
        AiVisualReviewJobEntity job = jobMapper.selectById(jobId);
        if (job == null) throw new IllegalArgumentException("视觉复核任务不存在");
        return job;
    }

    /**
     * 组合任务状态与复核结果，供界面统一展示。
     *
     * @param jobId 复核任务 ID
     * @return 任务状态与结果
     * */
    public Map<String, Object> view(String jobId) {
        AiVisualReviewJobEntity job = require(jobId);
        AiVisualReviewResultEntity result = resultMapper.selectOne(
                new QueryWrapper<AiVisualReviewResultEntity>().eq("job_id", jobId));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("job", job);
        view.put("result", result);
        return view;
    }
}
