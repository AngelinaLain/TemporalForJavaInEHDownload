package com.checker.web.dedupe;

import com.checker.model.dataobject.dedupe.AiVisualReviewJobEntity;
import com.checker.model.dataobject.dedupe.DedupeReviewEntity;
import com.checker.model.dto.dedupe.ResolveDedupeReviewRequest;
import com.checker.model.vo.dedupe.DedupeReviewCase;
import com.checker.service.dedupe.AiVisualReviewJobService;
import com.checker.service.dedupe.DedupeReviewService;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.checker.shared.DownloadStatus;
import com.checker.shared.Result;
import com.checker.config.workflow.EhWorkflowConfig;
import com.checker.model.dto.workflow.WorkflowSettings;
import com.checker.service.activity.workflow.WorkflowSettingsFactory;
import com.checker.entity.EhGalleriesEntity;
import com.checker.service.catalog.EhGalleriesService;
import com.checker.service.dedupe.GalleryDownloadClaimService;
import com.checker.service.catalog.GalleryPersistenceService;
import io.temporal.api.common.v1.WorkflowExecution;
import com.checker.service.workflow.GalleryWorkflowLauncher;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 提供疑似重复画廊的人工审核接口，并在用户确认后派发需要继续下载的版本。
 */
@RestController
@RequestMapping("/api/dedupe-reviews")
@Tag(name = "去重审核", description = "重复图库候选项审核与 AI 辅助判定")
@PreAuthorize("hasRole('ADMIN')")
public class DedupeReviewController {
    private final DedupeReviewService reviewService;
    private final EhGalleriesService galleriesService;
    private final GalleryDownloadClaimService claims;
    private final GalleryPersistenceService persistence;
    private final GalleryWorkflowLauncher launcher;
    private final EhWorkflowConfig workflowConfig;
    private final AiVisualReviewJobService visualReviewJobService;

    /**
     * 注入审核、画廊、下载认领、状态写入、工作流派发、工作流配置与 AI 复核任务服务。
     *
     * @param reviewService           去重审核服务
     * @param galleriesService        画廊数据服务
     * @param claims                  下载认领服务
     * @param persistence             画廊状态写入服务
     * @param launcher                单画廊工作流派发服务
     * @param workflowConfig          工作流配置
     * @param visualReviewJobService  AI 视觉复核任务服务
     */
    public DedupeReviewController(DedupeReviewService reviewService,
                                  EhGalleriesService galleriesService,
                                  GalleryDownloadClaimService claims,
                                  GalleryPersistenceService persistence,
                                  GalleryWorkflowLauncher launcher,
                                  EhWorkflowConfig workflowConfig,
                                  AiVisualReviewJobService visualReviewJobService) {
        this.reviewService = reviewService;
        this.galleriesService = galleriesService;
        this.claims = claims;
        this.persistence = persistence;
        this.launcher = launcher;
        this.workflowConfig = workflowConfig;
        this.visualReviewJobService = visualReviewJobService;
    }

    /**
     * 分页返回审核记录，并批量补充左右两本画廊的信息，方便并排比较。
     *
     * @param page     页码，从 1 开始
     * @param size     每页数量
     * @param decision 审核状态过滤，默认 PENDING
     * @return 含记录、总数与待处理数量的分页数据
     */
    @GetMapping
    public Result<Map<String, Object>> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "PENDING") String decision) {
        IPage<DedupeReviewEntity> result = reviewService.page(page, size, decision);
        List<Long> gids = result.getRecords().stream()
                .flatMap(review -> java.util.stream.Stream.of(review.getLeftGid(), review.getRightGid()))
                .distinct()
                .toList();
        Map<Long, EhGalleriesEntity> galleries = new HashMap<>();
        if (!gids.isEmpty()) {
            galleriesService.listByIds(gids).forEach(gallery -> galleries.put(gallery.getGid(), gallery));
        }
        List<DedupeReviewCase> cases = result.getRecords().stream()
                .map(review -> toCase(review, galleries))
                .toList();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("records", cases);
        payload.put("total", result.getTotal());
        payload.put("page", result.getCurrent());
        payload.put("size", result.getSize());
        payload.put("pendingCount", reviewService.countPending());
        return Result.success(payload);
    }

    /**
     * 为当前审核记录的候选对启动 AI 视觉复核，只提供辅助证据，不自动提交人工结论。
     *
     * @param id 审核记录 ID
     * @return 含任务 ID 与工作流 ID 的映射；参数错误返回 400，工作流启动失败返回 503
     */
    @PostMapping("/{id}/ai-review")
    public Result<Map<String, Object>> startAiReview(@PathVariable Long id) {
        try {
            DedupeReviewEntity review = reviewService.require(id);
            AiVisualReviewJobEntity job = visualReviewJobService.launch(review.getLeftGid(), review.getRightGid());
            return Result.success(Map.of("jobId", job.getId(), "workflowId", job.getWorkflowId()));
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return Result.error(400, exception.getMessage());
        } catch (RuntimeException exception) {
            return Result.error(503, "Temporal 工作流启动失败: " + exception.getMessage());
        }
    }
    /**
     * 使用当前参数更新这对画廊的视觉证据，只读取已有指纹，不重新读归档或修改人工结论。
     *
     * @param id 审核记录 ID
     * @return 更新后的审核记录；记录不存在时返回 404 错误
     */
    @PostMapping("/{id}/refresh-visual")
    public Result<DedupeReviewEntity> refreshVisual(@PathVariable Long id) {
        try {
            return Result.success(reviewService.refreshVisualEvidence(id));
        } catch (IllegalArgumentException exception) {
            return Result.error(404, exception.getMessage());
        }
    }

    /**
     * 保存人工结论，再为需要继续处理的画廊启动下载工作流。
     *
     * @param id             审核记录 ID
     * @param request        人工结论与首选画廊
     * @param authentication 当前登录管理员，为 null 时记为 admin
     * @return 含审核 ID、结论与派发工作流的映射；参数非法返回 400 错误
     */
    @PostMapping("/{id}/resolve")
    public Result<Map<String, Object>> resolve(@PathVariable Long id,
                                               @RequestBody ResolveDedupeReviewRequest request,
                                               Authentication authentication) {
        try {
            String reviewer = authentication == null ? "admin" : authentication.getName();
            DedupeReviewService.ResolutionOutcome outcome = reviewService.resolve(
                    id, request.getDecision(), request.getPreferredGid(), reviewer);
            List<Map<String, String>> workflows = dispatch(outcome.dispatchGids());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("reviewId", outcome.reviewId());
            payload.put("decision", outcome.decision());
            payload.put("dispatchGids", outcome.dispatchGids());
            payload.put("workflows", workflows);
            return Result.success(payload);
        } catch (IllegalArgumentException exception) {
            return Result.error(400, exception.getMessage());
        }
    }

    /**
     * 逐个为获准继续处理的画廊建立子任务，并返回实际派发的工作流标识。
     */
    private List<Map<String, String>> dispatch(List<Long> gids) {
        List<Map<String, String>> started = new ArrayList<>();
        WorkflowSettings settings = WorkflowSettingsFactory.snapshot(workflowConfig);
        for (Long gid : gids) {
            if (!claims.claimGalleryForDownload(gid)) continue;
            EhGalleriesEntity gallery = galleriesService.getById(gid);
            if (gallery == null) continue;
            String workflowId = "dedupe-review-" + gid + "-" + UUID.randomUUID();
            try {
                WorkflowExecution execution = launcher.start(workflowId, gallery, false, settings);
                started.add(Map.of(
                        "gid", String.valueOf(gid),
                        "workflowId", execution.getWorkflowId(),
                        "runId", execution.getRunId()));
            } catch (RuntimeException exception) {
                persistence.updateGalleryStatus(gid, DownloadStatus.PENDING.getValue());
                throw exception;
            }
        }
        return started;
    }

    /**
     * 把审核结论、视觉证据和两侧画廊组合成前端审核卡片所需的数据。
     */
    private DedupeReviewCase toCase(DedupeReviewEntity review,
                                    Map<Long, EhGalleriesEntity> galleries) {
        return DedupeReviewCase.builder()
                .id(review.getId())
                .candidateKey(review.getCandidateKey())
                .matchScore(review.getMatchScore())
                .matchReason(review.getMatchReason())
                .visualSimilarity(review.getVisualSimilarity())
                .visualMatchedPages(review.getVisualMatchedPages())
                .visualSampleCoverage(review.getVisualSampleCoverage())
                .visualOrderConsistency(review.getVisualOrderConsistency())
                .visualRecommendedGid(review.getVisualRecommendedGid())
                .visualQualityDelta(review.getVisualQualityDelta())
                .visualReason(review.getVisualReason())
                .visualAlgorithmVersion(review.getVisualAlgorithmVersion())
                .recommendedGid(review.getRecommendedGid())
                .decision(review.getDecision())
                .preferredGid(review.getPreferredGid())
                .reviewedBy(review.getReviewedBy())
                .reviewedAt(review.getReviewedAt())
                .createdAt(review.getCreatedAt())
                .left(galleries.get(review.getLeftGid()))
                .right(galleries.get(review.getRightGid()))
                .build();
    }
}
