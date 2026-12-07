package com.checker.model.dataobject.archive;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import lombok.Data;

import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * 保存数据库画廊与群晖归档之间的待核对关系，包括候选文件和封面对比结果。
 */
@Data
@TableName(value = "eh_archive_sync_reviews", autoResultMap = true)
public class ArchiveSyncReviewEntity {
    /** 画廊 GID，同时作为主键。 */
    @TableId(type = IdType.INPUT)
    private Long gid;
    /** 画廊标题。 */
    private String title;
    /** 期望的归档文件名。 */
    private String expectedFilename;
    /** 人工选定的归档文件名。 */
    private String selectedFilename;
    /** 候选归档文件名列表。 */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private List<String> candidateFilenames;
    /** 各候选文件的封面对比得分，键为文件名。 */
    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, Integer> coverScores;
    /** 封面比对状态。 */
    private String coverStatus;
    /** 封面比对说明。 */
    private String coverMessage;
    /** 封面比对时间。 */
    private Date coverCheckedAt;
    /** 匹配方式，区分自动匹配与人工指定。 */
    private String matchType;
    /** 审核状态。 */
    private String status;
    /** 审核说明。 */
    private String message;
    /** 创建时间。 */
    private Date createdAt;
    /** 更新时间。 */
    private Date updatedAt;
}
