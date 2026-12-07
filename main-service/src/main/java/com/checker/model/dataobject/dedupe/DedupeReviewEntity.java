package com.checker.model.dataobject.dedupe;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.util.Date;

/**
 * 保存两条疑似重复画廊的比较证据和人工结论，记录最终保留哪个版本。
 */
@Data
@TableName("eh_dedupe_reviews")
public class DedupeReviewEntity implements Serializable {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 候选组键，用于锁定同一对画廊。 */
    private String candidateKey;
    /** 左侧画廊 GID。 */
    private Long leftGid;
    /** 右侧画廊 GID。 */
    private Long rightGid;
    /** 标题匹配得分。 */
    private Integer matchScore;
    /** 标题匹配原因。 */
    private String matchReason;
    /** 视觉相似度。 */
    private Integer visualSimilarity;
    /** 视觉匹配页数。 */
    private Integer visualMatchedPages;
    /** 视觉采样覆盖率。 */
    private Integer visualSampleCoverage;
    /** 视觉页序一致性。 */
    private Integer visualOrderConsistency;
    /** 视觉推荐保留的画廊 GID。 */
    private Long visualRecommendedGid;
    /** 视觉质量差值。 */
    private Integer visualQualityDelta;
    /** 视觉判断说明。 */
    private String visualReason;
    /** 视觉算法版本。 */
    private Integer visualAlgorithmVersion;
    /** 系统推荐保留的画廊 GID。 */
    private Long recommendedGid;
    /** 审核结论。 */
    private String decision;
    /** 人工确认保留的画廊 GID。 */
    private Long preferredGid;
    /** 审核人。 */
    private String reviewedBy;
    /** 审核时间。 */
    private Date reviewedAt;
    /** 创建时间。 */
    @TableField(fill = FieldFill.INSERT)
    private Date createdAt;
    /** 更新时间。 */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Date updatedAt;
}
