package com.checker.model.dataobject.dedupe;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

/**
 * 保存 AI 视觉复核的判断、相似度和理由，作为人工去重审核的参考证据。
 */
@Data
@TableName("ai_visual_review_results")
public class AiVisualReviewResultEntity {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 所属复核任务主键。 */
    private String jobId;
    /** 判断结论，如重复、不重复。 */
    private String decision;
    /** 结论置信度，取值 0-1。 */
    private BigDecimal confidence;
    /** 特征向量相似度。 */
    private BigDecimal embeddingSimilarity;
    /** 感知哈希相似度。 */
    private BigDecimal perceptualHashSimilarity;
    /** 匹配上的页数。 */
    private Integer matchedPages;
    /** 参与比较的页数。 */
    private Integer comparedPages;
    /** 页序一致性，取值 0-1。 */
    private BigDecimal pageOrderConsistency;
    /** 判断理由。 */
    private String reason;
    /** 是否需要人工复核。 */
    private Boolean requiresHumanReview;
    /** 是否实际调用了大模型。 */
    private Boolean llmUsed;
    /** 是否向模型传输了图片。 */
    private Boolean imagesTransmitted;
    /** 创建时间。 */
    private Date createdAt;
}
