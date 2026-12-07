package com.checker.model.dto.ai;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

import java.math.BigDecimal;

/**
 * 接收某种 AI 用途的模型选择、提示词、图片权限和相似度阈值设置。
 *
 * @param providerId 绑定的供应商 ID，可为空，表示尚未绑定供应商
 * @param model 该用途使用的模型名，可为空，表示沿用供应商的默认模型
 * @param analysisMode 分析模式，仅支持 EMBEDDING_ONLY、EMBEDDING_TEXT_LLM 与 VISION_LLM
 * @param allowImageTransmission 是否允许向该用途发送本地图片，仅视觉 LLM 模式允许
 * @param includeMetadata 是否把标题、标签等元数据一并发送
 * @param samplePageCount 每个画廊抽样的页面数量，取值 1 至 8，可为空
 * @param ambiguousMinSimilarity 模糊区间相似度下限，取值 0 至 1，须小于高相似阈值
 * @param highSimilarity 高相似度阈值，取值 0 至 1，须大于模糊区间下限
 * @param prompt 自定义提示词，为空表示使用默认提示词
 */
public record AiUseCaseRequest(
        Long providerId,
        String model,
        @NotBlank String analysisMode,
        Boolean allowImageTransmission,
        Boolean includeMetadata,
        @Min(1) @Max(8) Integer samplePageCount,
        @DecimalMin("0.0") @DecimalMax("1.0") BigDecimal ambiguousMinSimilarity,
        @DecimalMin("0.0") @DecimalMax("1.0") BigDecimal highSimilarity,
        String prompt) {
}
