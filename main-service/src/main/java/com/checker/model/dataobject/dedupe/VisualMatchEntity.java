package com.checker.model.dataobject.dedupe;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 保存两本画廊按抽样页面比较后的相似度、匹配页数和推荐版本。
 */
@Data
@TableName("eh_visual_matches")
public class VisualMatchEntity {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 左侧画廊 GID。 */
    private Long leftGid;
    /** 右侧画廊 GID。 */
    private Long rightGid;
    /** 相似度，取值 0-100。 */
    private Integer similarity;
    /** 匹配上的页数。 */
    private Integer matchedPages;
    /** 左侧抽取的样本页数。 */
    private Integer leftSamples;
    /** 右侧抽取的样本页数。 */
    private Integer rightSamples;
    /** 样本覆盖率，取值 0-100。 */
    private Integer sampleCoverage;
    /** 页序一致性，取值 0-100。 */
    private Integer orderConsistency;
    /** 证据不足时必须把旧推荐清为空，不能被默认的“空值不更新”策略跳过。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long recommendedGid;
    /** 质量差值，正数表示右侧更优。 */
    private Integer qualityDelta;
    /** 判断理由。 */
    private String reason;
    /** 算法版本。 */
    private Integer algorithmVersion;
    /** 创建时间。 */
    private Date createdAt;
    /** 更新时间。 */
    private Date updatedAt;
}
