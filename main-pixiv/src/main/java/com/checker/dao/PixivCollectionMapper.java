package com.checker.dao;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.checker.model.dataobject.PixivCollection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * Pixiv 收藏夹表的数据访问接口。
 */
@Mapper
public interface PixivCollectionMapper extends BaseMapper<PixivCollection> {
    /**
     * 查询全部收藏夹并附带作品数量。
     *
     * @return 按名称排序的收藏夹列表，itemCount 字段为作品数
     */
    @Select("SELECT c.*, COUNT(i.novel_id) AS item_count FROM pixiv_collections c " +
            "LEFT JOIN pixiv_collection_items i ON i.collection_id=c.id GROUP BY c.id ORDER BY c.name")
    List<PixivCollection> listWithCounts();

    /**
     * 写入收藏夹对应的 Komga 收藏 ID。
     *
     * @param id      收藏夹主键
     * @param komgaId Komga 收藏 ID
     * @return 受影响行数
     */
    @Update("UPDATE pixiv_collections SET komga_collection_id=#{komgaId} WHERE id=#{id}")
    int setKomgaId(@Param("id") long id, @Param("komgaId") String komgaId);
}
