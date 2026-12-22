package com.checker.web.dedupe;

import com.checker.dedupe.GalleryVisualMatching;
import com.checker.model.dataobject.dedupe.AiVisualReviewJobEntity;
import com.checker.model.dataobject.dedupe.VisualRefreshJobEntity;
import com.checker.service.dedupe.AiVisualReviewJobService;
import com.checker.service.dedupe.VisualHistoryRefreshService;
import com.checker.service.dedupe.VisualFingerprintService;
import org.springframework.web.bind.annotation.RequestParam;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.checker.shared.Result;
import com.checker.shared.Constants;
import com.checker.service.workflow.VisualReviewWorkflow;
import io.temporal.client.WorkflowClient;
import io.temporal.api.common.v1.WorkflowExecution;
import io.temporal.client.WorkflowOptions;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 提供视觉指纹刷新与 AI 视觉复核的任务入口，返回进度和辅助判断结果。
 */
@RestController
@RequestMapping("/api/visual-dedup")
@Tag(name = "视觉去重", description = "视觉指纹刷新与 AI 去重审核")
@PreAuthorize("hasRole('ADMIN')")
public class VisualDeduplicationController {
    private final VisualHistoryRefreshService refreshService;
    private final AiVisualReviewJobService reviewJobService;
    private final WorkflowClient workflowClient;
    private final VisualFingerprintService fingerprints;

    /**
     * 注入指纹刷新、AI 复核任务与 Temporal 工作流客户端。
     *
     * @param refreshService   视觉指纹刷新服务
     * @param reviewJobService AI 视觉复核任务服务
     * @param workflowClient   Temporal 工作流客户端
     */
    public VisualDeduplicationController(VisualHistoryRefreshService refreshService,
                                         AiVisualReviewJobService reviewJobService,
                                         WorkflowClient workflowClient, VisualFingerprintService fingerprints) {
        this.refreshService = refreshService;
        this.reviewJobService = reviewJobService;
        this.workflowClient = workflowClient;
        this.fingerprints = fingerprints;
    }

    @GetMapping("/compare")
    public Result<Map<String, Object>> compare(@RequestParam("leftGid") long leftGid,
                                               @RequestParam("rightGid") long rightGid) {
        if (leftGid <= 0 || rightGid <= 0 || leftGid == rightGid) return Result.error(400, "请选择两个不同的有效 GID");
        return Result.success(fingerprints.comparison(leftGid, rightGid));
    }

    /**
     * 返回当前指纹算法版本、已生成数量和最近任务状态。
     *
     * @return 状态数据
     */
    @GetMapping("/status")
    public Result<Map<String, Object>> status() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("algorithmVersion", GalleryVisualMatching.ALGORITHM_VERSION);
        payload.put("partialGalleries", refreshService.partialGalleries());
        payload.put("hashedGalleries", refreshService.hashedGalleries());
        payload.put("fingerprintedGalleries", refreshService.fingerprintedGalleries());
        VisualRefreshJobEntity latestJob = refreshService.latest();
        payload.put("latestJob", latestJob);
        payload.put("failedGalleries", refreshService.failures(latestJob == null ? null : latestJob.getId()));
        return Result.success(payload);
    }

    /**
     * 启动历史画廊指纹刷新，可按请求决定是否强制重新计算。
     *
     * @param request 可选请求体，force 为 true 时强制重新计算
     * @return 刷新任务实体；已有刷新任务运行时返回 409 错误
     */
    @PostMapping("/refresh")
    public Result<VisualRefreshJobEntity> refresh(@RequestBody(required = false) Map<String, Boolean> request) {
        try {
            boolean force = request != null && Boolean.TRUE.equals(request.get("force"));
            return Result.success(refreshService.start(force));
        } catch (IllegalStateException exception) {
            return Result.error(409, exception.getMessage());
        }
    }

    /**
     * 对用户指定的画廊重新计算归档指纹，常用于重试失败项。
     *
     * @param request 需要重试的画廊 GID 列表
     * @return 刷新任务实体；参数非法返回 400 错误，任务冲突返回 409 错误
     */
    @PostMapping("/refresh/retry")
    public Result<VisualRefreshJobEntity> retry(@RequestBody RetryRequest request) {
        try {
            return Result.success(refreshService.retry(request == null ? null : request.gids()));
        } catch (IllegalArgumentException exception) {
            return Result.error(400, exception.getMessage());
        } catch (IllegalStateException exception) {
            return Result.error(409, exception.getMessage());
        }
    }

    /**
     * 为两本画廊启动视觉复核，参数不合法或服务不可用时返回可读错误。
     *
     * @param request 左侧与右侧画廊 GID
     * @return 含任务 ID 与工作流 ID 的映射；参数错误返回 400，工作流启动失败返回 503
     */
    @PostMapping("/ai-review")
    public Result<Map<String, Object>> startAiReview(@RequestBody AiReviewRequest request) {
        AiVisualReviewJobEntity job = null;
        try {
            if (request == null) return Result.error(400, "请求不能为空");
            job = reviewJobService.launch(request.leftGid(), request.rightGid());
            return Result.success(Map.of("jobId", job.getId(), "workflowId", job.getWorkflowId()));
        } catch (IllegalArgumentException | IllegalStateException exception) {
            if (job != null && job.getWorkflowId() == null) reviewJobService.markLaunchFailed(job.getId(), exception);
            return Result.error(400, exception.getMessage());
        } catch (RuntimeException exception) {
            if (job != null) reviewJobService.markLaunchFailed(job.getId(), exception);
            return Result.error(503, "Temporal 工作流启动失败: " + exception.getMessage());
        }
    }

    /**
     * 读取指定 AI 视觉复核任务及其判断结果。
     *
     * @param jobId 复核任务 ID
     * @return 任务详情；任务不存在时返回 404 错误
     */
    @GetMapping("/ai-review/{jobId}")
    public Result<Map<String, Object>> aiReview(@org.springframework.web.bind.annotation.PathVariable String jobId) {
        try {
            return Result.success(reviewJobService.view(jobId));
        } catch (IllegalArgumentException exception) {
            return Result.error(404, exception.getMessage());
        }
    }

    /**
     * 重试指纹刷新的请求参数。
     *
     * @param gids 需要重试的画廊 GID 列表，为 null 时由服务按最近任务推断
     */
    public record RetryRequest(List<Long> gids) {
    }

    /**
     * 启动 AI 视觉复核的请求参数。
     *
     * @param leftGid  左侧画廊 GID
     * @param rightGid 右侧画廊 GID
     */
    public record AiReviewRequest(long leftGid, long rightGid) {
    }
}
