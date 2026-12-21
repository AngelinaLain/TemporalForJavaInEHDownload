package com.checker.dao.dedupe;

import com.checker.model.dataobject.dedupe.GalleryPageEmbeddingEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;

/**
 * 读写抽样页的图像特征向量，供视觉复核重复利用已有计算结果。
 */
@Mapper
public interface GalleryPageEmbeddingMapper extends BaseMapper<GalleryPageEmbeddingEntity> {
    /** 不同候选对可以同时复核同一 GID。直接按唯一键写入，避免并发插入冲突。 */
    @Insert("""
            INSERT INTO eh_gallery_page_embeddings
                (gid, page_index, crop_type, model_name, model_version, dimensions, embedding, source_fingerprint)
            VALUES (#{gid}, #{pageIndex}, #{cropType}, #{modelName}, #{modelVersion},
                    #{dimensions}, #{embedding}, #{sourceFingerprint})
            ON DUPLICATE KEY UPDATE model_name = #{modelName}, dimensions = #{dimensions},
                embedding = #{embedding}, source_fingerprint = #{sourceFingerprint}
            """)
    int upsert(GalleryPageEmbeddingEntity entity);
}
