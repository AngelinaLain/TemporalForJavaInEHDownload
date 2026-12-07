package com.checker.model.dataobject.dedupe;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 记录历史视觉指纹刷新中失败的画廊和原因，供后续定向重试。
 */
@Data
@TableName("eh_visual_refresh_failures")
public class VisualRefreshFailureEntity {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 所属刷新任务主键。 */
    private String jobId;
    /** 失败的画廊 GID。 */
    private Long gid;
    /** 失败原因。 */
    private String error;
    /** 创建时间。 */
    private Date createdAt;
}
