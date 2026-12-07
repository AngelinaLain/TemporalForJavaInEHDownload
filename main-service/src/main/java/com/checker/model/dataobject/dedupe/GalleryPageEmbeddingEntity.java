package com.checker.model.dataobject.dedupe;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 保存画廊抽样页的图像向量及模型版本，供视觉相似度比较时复用。
 */
@Data
@TableName("eh_gallery_page_embeddings")
public class GalleryPageEmbeddingEntity {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 画廊 GID。 */
    private Long gid;
    /** 页序号，从 0 开始。 */
    private Integer pageIndex;
    /** 裁剪区域类型，如整页或中心区域。 */
    private String cropType;
    /** 生成向量的模型名称。 */
    private String modelName;
    /** 生成向量的模型版本。 */
    private String modelVersion;
    /** 向量维度。 */
    private Integer dimensions;
    /** 小端序保存的浮点向量。 */
    private byte[] embedding;
    /** 来源图片指纹，用于判断是否需要重新计算。 */
    private String sourceFingerprint;
    /** 创建时间。 */
    private Date createdAt;
    /** 更新时间。 */
    private Date updatedAt;
}
