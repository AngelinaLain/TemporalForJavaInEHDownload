package com.checker.model.dataobject.dedupe;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 保存两本画廊进行 AI 视觉复核时的任务进度及配置快照，便于恢复和查询结果。
 */
@Data
@TableName("ai_visual_review_jobs")
public class AiVisualReviewJobEntity {
    /** 任务主键。 */
    @TableId(type = IdType.INPUT)
    private String id;
    /** 发起该任务的工作流标识。 */
    private String workflowId;
    /** 左侧画廊 GID。 */
    private Long leftGid;
    /** 右侧画廊 GID。 */
    private Long rightGid;
    /** 任务状态。 */
    private String status;
    /** 分析方式，如纯文本或视觉。 */
    private String analysisMode;
    /** 选用的模型供应商主键。 */
    private Long providerId;
    /** 选用的模型名称。 */
    private String model;
    /** 选用的提示词版本主键。 */
    private Long promptVersionId;
    /** 是否允许传输图片。 */
    private Boolean allowImageTransmission;
    /** 是否附带元数据。 */
    private Boolean includeMetadata;
    /** 抽样页数。 */
    private Integer samplePageCount;
    /** 疑似重复的相似度下限。 */
    private java.math.BigDecimal ambiguousMinSimilarity;
    /** 高度相似的相似度下限。 */
    private java.math.BigDecimal highSimilarity;
    /** 最近一次失败原因。 */
    private String lastError;
    /** 创建时间。 */
    private Date createdAt;
    /** 开始执行时间。 */
    private Date startedAt;
    /** 结束时间。 */
    private Date finishedAt;
    /** 更新时间。 */
    private Date updatedAt;
}
