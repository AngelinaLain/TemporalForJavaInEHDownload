package com.checker.model.dataobject.dedupe;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 画廊当前可用的视觉证据。向量本体仍按页、按模型版本复用。 */
@Data
@TableName("eh_gallery_visual_index")
public class VisualIndexEntity {
    @TableId(type = IdType.INPUT)
    private Long gid;
    private int algorithmVersion;
    private String backend;
    private String dinoVersion;
    private String clipVersion;
    private String labels;
    private int sampleCount;
    private boolean complete;
    private String warning;
}
