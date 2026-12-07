package com.checker.model.vo.dedupe;

import com.checker.entity.EhGalleriesEntity;
import lombok.Builder;
import lombok.Data;

import java.util.Date;

/**
 * 去重审核卡片，把审核记录、左右两本画廊和视觉比对证据一起返回给前端，方便并排核对。
 *
 * <p>其中匹配分与相似度均为 0-100 的整数，覆盖率与画质差为百分点。</p>
 */
@Data
@Builder
public class DedupeReviewCase {
    /** 去重审核记录 ID。 */
    private Long id;
    /** 候选对稳定标识，由左右两本画廊的 GID 组合而成，用于跨批次定位同一对画廊。 */
    private String candidateKey;
    /** 元数据匹配分（0-100）。 */
    private Integer matchScore;
    /** 元数据匹配依据说明。 */
    private String matchReason;
    /** 视觉比对综合相似度（0-100）。 */
    private Integer visualSimilarity;
    /** 视觉比对中匹配成功的采样页数量。 */
    private Integer visualMatchedPages;
    /** 匹配页占较少一侧采样页的覆盖率（%）。 */
    private Integer visualSampleCoverage;
    /** 匹配页的页序一致性（0-100）。 */
    private Integer visualOrderConsistency;
    /** 视觉比对推荐的保留 GID，证据不足或画质差距不够时为空。 */
    private Long visualRecommendedGid;
    /** 左右两侧的画质评分差（百分点）。 */
    private Integer visualQualityDelta;
    /** 视觉比对结论说明。 */
    private String visualReason;
    /** 视觉比对算法版本号，用于区分不同算法产出的历史证据。 */
    private Integer visualAlgorithmVersion;
    /** 系统最终推荐保留的 GID。 */
    private Long recommendedGid;
    /** 审核结论，取值为 PENDING、MATCH、DIFFERENT 或 VARIANT。 */
    private String decision;
    /** 人工确认保留的 GID，仅 MATCH 结论有值。 */
    private Long preferredGid;
    /** 审核人。 */
    private String reviewedBy;
    /** 审核时间。 */
    private Date reviewedAt;
    /** 审核记录创建时间。 */
    private Date createdAt;
    /** 左侧画廊实体。 */
    private EhGalleriesEntity left;
    /** 右侧画廊实体。 */
    private EhGalleriesEntity right;
}
