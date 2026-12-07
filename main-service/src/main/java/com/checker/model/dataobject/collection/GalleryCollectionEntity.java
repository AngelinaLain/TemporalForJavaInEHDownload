package com.checker.model.dataobject.collection;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 保存本系统中由用户维护的画廊合集名称、说明及修改时间。
 */
@Data
@TableName("eh_gallery_collections")
public class GalleryCollectionEntity {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 合集名称。 */
    private String name;
    /** 合集说明。 */
    private String description;
    /** 创建时间。 */
    private Date createdAt;
    /** 更新时间。 */
    private Date updatedAt;
}
