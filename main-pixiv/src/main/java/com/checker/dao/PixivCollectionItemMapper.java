package com.checker.dao;

import com.checker.model.dataobject.PixivNovel;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface PixivCollectionItemMapper {
    @Insert("INSERT INTO pixiv_collection_items(collection_id,novel_id,series_id,komga_book_id,archive_path) " +
            "VALUES(#{collectionId},#{novelId},#{seriesId},#{bookId},#{path}) ON DUPLICATE KEY UPDATE " +
            "series_id=VALUES(series_id),komga_book_id=VALUES(komga_book_id),archive_path=VALUES(archive_path)")
    int upsert(@Param("collectionId") long collectionId, @Param("novelId") long novelId,
               @Param("seriesId") Long seriesId, @Param("bookId") String bookId, @Param("path") String path);

    @Select("SELECT n.* FROM pixiv_collection_items i JOIN pixiv_novels n ON n.novel_id=i.novel_id " +
            "WHERE i.collection_id=#{collectionId} ORDER BY i.created_at DESC LIMIT 200")
    List<PixivNovel> listNovels(@Param("collectionId") long collectionId);
}
