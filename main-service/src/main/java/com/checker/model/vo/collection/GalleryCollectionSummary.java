package com.checker.model.vo.collection;

import lombok.Builder;
import lombok.Data;

import java.util.Date;

/**
 * 合集列表项，返回合集名称、说明、成员数量与更新时间等摘要信息。
 */
@Data
@Builder
public class GalleryCollectionSummary {
    /** 合集 ID。 */
    private Long id;
    /** 合集名称。 */
    private String name;
    /** 合集说明。 */
    private String description;
    /** 合集包含的画廊数量。 */
    private Long itemCount;
    /** 合集最近更新时间。 */
    private Date updatedAt;
}
