package com.checker.model.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Pixiv 收藏夹实体，对应 {@code pixiv_collections} 表。
 */
@Data
@TableName("pixiv_collections")
public class PixivCollection {
    /** 收藏夹主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String description;
    /** 对应的 Komga 收藏 ID，未同步时为空。 */
    private String komgaCollectionId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /** 收藏夹内作品数量，非表字段。 */
    @TableField(exist = false)
    private Integer itemCount;
}
