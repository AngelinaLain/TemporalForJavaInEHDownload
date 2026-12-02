package com.checker.dao;

import com.checker.model.dataobject.PixivSubscriptionItem;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface PixivSubscriptionItemMapper {
    @Insert("INSERT IGNORE INTO pixiv_subscription_items(subscription_id,novel_id,series_id,title) " +
            "VALUES(#{subscriptionId},#{novelId},#{seriesId},#{title})")
    int insertIfAbsent(@Param("subscriptionId") long subscriptionId, @Param("novelId") long novelId,
                       @Param("seriesId") Long seriesId, @Param("title") String title);

    @Update("UPDATE pixiv_subscription_items SET status=#{status} WHERE subscription_id=#{subscriptionId} " +
            "AND novel_id=#{novelId}")
    int status(@Param("subscriptionId") long subscriptionId, @Param("novelId") long novelId,
               @Param("status") String status);

    @Update("UPDATE pixiv_subscription_items SET status=#{status} WHERE novel_id=#{novelId}")
    int statusByNovel(@Param("novelId") long novelId, @Param("status") String status);

    @Update("UPDATE pixiv_subscription_items SET status=#{status} WHERE series_id=#{seriesId} " +
            "AND status IN ('DISCOVERED','IMPORTING','FAILED')")
    int statusBySeries(@Param("seriesId") long seriesId, @Param("status") String status);

    @Select("SELECT * FROM pixiv_subscription_items WHERE subscription_id=#{subscriptionId} " +
            "ORDER BY discovered_at DESC LIMIT 200")
    List<PixivSubscriptionItem> list(@Param("subscriptionId") long subscriptionId);

    @Select("SELECT COUNT(*) FROM pixiv_subscription_items WHERE subscription_id=#{subscriptionId} " +
            "AND status IN ('DISCOVERED','FAILED')")
    int pendingCount(@Param("subscriptionId") long subscriptionId);

    @Select("SELECT COUNT(*) FROM pixiv_subscription_items WHERE subscription_id=#{subscriptionId} " +
            "AND status='IMPORTING'")
    int importingCount(@Param("subscriptionId") long subscriptionId);
}
