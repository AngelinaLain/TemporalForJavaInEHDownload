package com.checker.model.dataobject.ai;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.util.Date;

/**
 * 保存每种 AI 任务选用的模型、分析方式、图片传输权限和判断阈值。
 */
@Data
@TableName("ai_use_case_configs")
public class AiUseCaseConfigEntity {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** AI 用途标识。 */
    private String useCase;
    /** 选用的模型供应商主键。 */
    private Long providerId;
    /** 选用的模型名称，为空时使用供应商默认模型。 */
    private String model;
    /** 分析方式，如纯文本或视觉。 */
    private String analysisMode;
    /** 是否允许向该供应商传输图片。 */
    private Boolean allowImageTransmission;
    /** 是否附带画廊元数据。 */
    private Boolean includeMetadata;
    /** 视觉复核时抽取的页数。 */
    private Integer samplePageCount;
    /** 判定为疑似重复的相似度下限。 */
    private BigDecimal ambiguousMinSimilarity;
    /** 判定为高度相似的相似度下限。 */
    private BigDecimal highSimilarity;
    /** 选用的提示词版本主键。 */
    private Long promptVersionId;
    /** 创建时间。 */
    private Date createdAt;
    /** 更新时间。 */
    private Date updatedAt;
}
