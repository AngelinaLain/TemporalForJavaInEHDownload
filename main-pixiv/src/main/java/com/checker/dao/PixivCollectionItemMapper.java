package com.checker.dao;

import com.checker.model.dataobject.PixivNovel;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * Pixiv 收藏夹作品关联表的数据访问接口。
 */
@Mapper
public interface PixivCollectionItemMapper {
    /**
     * 插入或更新收藏夹与作品的关联记录。
     *
     * @param collectionId 收藏夹主键
     * @param novelId      作品 ID
     * @param seriesId     系列 ID，可为空
     * @param bookId       Komga 书籍 ID，可为空
     * @param path         归档文件路径，可为空
     * @return 受影响行数
     */
    @Insert("INSERT INTO pixiv_collection_items(collection_id,novel_id,series_id,komga_book_id,archive_path) " +
            "VALUES(#{collectionId},#{novelId},#{seriesId},#{bookId},#{path}) ON DUPLICATE KEY UPDATE " +
            "series_id=VALUES(series_id),komga_book_id=VALUES(komga_book_id),archive_path=VALUES(archive_path)")
    int upsert(@Param("collectionId") long collectionId, @Param("novelId") long novelId,
               @Param("seriesId") Long seriesId, @Param("bookId") String bookId, @Param("path") String path);

    /**
     * 查询收藏夹内的作品，按加入时间倒序取前 200 条。
     *
     * @param collectionId 收藏夹主键
     * @return 作品列表，收藏夹为空时返回空列表
     */
    @Select("SELECT n.* FROM pixiv_collection_items i JOIN pixiv_novels n ON n.novel_id=i.novel_id " +
            "WHERE i.collection_id=#{collectionId} ORDER BY i.created_at DESC LIMIT 200")
    List<PixivNovel> listNovels(@Param("collectionId") long collectionId);
}
