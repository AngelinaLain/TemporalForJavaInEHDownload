package com.checker.dao;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.checker.model.dataobject.PixivCollection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface PixivCollectionMapper extends BaseMapper<PixivCollection> {
    @Select("SELECT c.*, COUNT(i.novel_id) AS item_count FROM pixiv_collections c " +
            "LEFT JOIN pixiv_collection_items i ON i.collection_id=c.id GROUP BY c.id ORDER BY c.name")
    List<PixivCollection> listWithCounts();

    @Update("UPDATE pixiv_collections SET komga_collection_id=#{komgaId} WHERE id=#{id}")
    int setKomgaId(@Param("id") long id, @Param("komgaId") String komgaId);
}
