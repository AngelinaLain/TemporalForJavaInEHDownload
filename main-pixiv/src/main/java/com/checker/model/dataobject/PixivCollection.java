package com.checker.model.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("pixiv_collections")
public class PixivCollection {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String description;
    private String komgaCollectionId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    @TableField(exist = false)
    private Integer itemCount;
}
