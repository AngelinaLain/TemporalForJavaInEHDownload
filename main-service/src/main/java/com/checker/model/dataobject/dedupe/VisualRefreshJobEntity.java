package com.checker.model.dataobject.dedupe;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 保存批量刷新视觉指纹的进度、当前画廊和失败计数，服务重启后仍可查询任务记录。
 */
@Data
@TableName("eh_visual_refresh_jobs")
public class VisualRefreshJobEntity {
    /** 任务主键。 */
    @TableId(type = IdType.INPUT)
    private String id;
    /** 任务状态。 */
    private String status;
    /** 是否强制重算已有指纹。 */
    private Boolean forceRefresh;
    /** 目标算法版本。 */
    private Integer algorithmVersion;
    /** 待处理画廊总数。 */
    private Integer total;
    /** 已处理数量。 */
    private Integer processed;
    /** 成功数量。 */
    private Integer succeeded;
    /** 失败数量。 */
    private Integer failed;
    /** 当前正在处理的画廊 GID。 */
    private Long currentGid;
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
