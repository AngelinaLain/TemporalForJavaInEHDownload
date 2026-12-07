package com.checker.model.vo.collection;

import lombok.Builder;
import lombok.Data;

/**
 * 合集推荐候选对象，向前端返回建议加入合集的画廊及其推荐依据。
 *
 * <p>推荐分与各分项相似度均为 0-100 的整数，数值越高表示该画廊与目标合集越接近。</p>
 */
@Data
@Builder
public class GalleryCollectionCandidate {
    /** 画廊 GID。 */
    private Long gid;
    /** 画廊标题。 */
    private String title;
    /** 画廊原始语言标题。 */
    private String originalTitle;
    /** 画廊详情页地址。 */
    private String galleryUrl;
    /** 画廊页数。 */
    private Integer pageCount;
    /** 画廊评分。 */
    private Double rating;
    /** 目标合集 ID。 */
    private Long collectionId;
    /** 目标合集名称。 */
    private String collectionName;
    /** 综合推荐分（0-100）。 */
    private Integer score;
    /** 标题相似度（0-100）。 */
    private Integer titleSimilarity;
    /** 封面相似度（0-100），缺少视觉指纹时为空。 */
    private Integer coverSimilarity;
    /** 作者、原作等标签的相似度（0-100）。 */
    private Integer metadataSimilarity;
    /** 推荐理由，由各分项得分拼接而成，便于前端直接展示。 */
    private String reason;
}
