package com.checker.dao;

import com.checker.model.dataobject.PixivSubscriptionItem;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * Pixiv 订阅明细表的数据访问接口，记录订阅发现的作品及其导入状态。
 */
@Mapper
public interface PixivSubscriptionItemMapper {
    /**
     * 插入订阅明细，已存在时忽略。
     *
     * @param subscriptionId 订阅主键
     * @param novelId        作品 ID
     * @param seriesId       系列 ID，可为空
     * @param title          作品标题
     * @return 受影响行数，已存在时为 0
     */
    @Insert("INSERT IGNORE INTO pixiv_subscription_items(subscription_id,novel_id,series_id,title) " +
            "VALUES(#{subscriptionId},#{novelId},#{seriesId},#{title})")
    int insertIfAbsent(@Param("subscriptionId") long subscriptionId, @Param("novelId") long novelId,
                       @Param("seriesId") Long seriesId, @Param("title") String title);

    /** 发现和加入导入队列在同一条 SQL 中完成，重复发现不覆盖已有状态。 */
    @Insert("INSERT IGNORE INTO pixiv_subscription_items(subscription_id,novel_id,series_id,title,status) " +
            "VALUES(#{subscriptionId},#{novelId},#{seriesId},#{title},'PENDING')")
    int enqueue(@Param("subscriptionId") long subscriptionId, @Param("novelId") long novelId,
                @Param("seriesId") Long seriesId, @Param("title") String title);

    // 旧版本 CURRENT 模式启动失败会留下 DISCOVERED。NEW_ONLY 的首轮基线不能补收。
    @Select("SELECT novel_id FROM pixiv_subscription_items WHERE subscription_id=#{id} AND " +
            "(status IN ('PENDING','FAILED') OR (#{includeCurrent} AND status='DISCOVERED')) " +
            "ORDER BY updated_at,novel_id LIMIT 200")
    List<Long> pendingSearch(@Param("id") long id, @Param("includeCurrent") boolean includeCurrent);

    @Update("UPDATE pixiv_subscription_items SET status='IMPORTING' WHERE subscription_id=#{id} " +
            "AND novel_id=#{novelId} AND status IN ('PENDING','FAILED','DISCOVERED')")
    int claimImport(@Param("id") long id, @Param("novelId") long novelId);

    @Update("UPDATE pixiv_subscription_items SET status='FAILED' WHERE subscription_id=#{id} " +
            "AND novel_id=#{novelId} AND status='IMPORTING'")
    int launchFailed(@Param("id") long id, @Param("novelId") long novelId);

    /**
     * 按订阅与作品更新明细状态。
     *
     * @param subscriptionId 订阅主键
     * @param novelId        作品 ID
     * @param status         目标状态
     * @return 受影响行数
     */
    @Update("UPDATE pixiv_subscription_items SET status=#{status} WHERE subscription_id=#{subscriptionId} " +
            "AND novel_id=#{novelId}")
    int status(@Param("subscriptionId") long subscriptionId, @Param("novelId") long novelId,
               @Param("status") String status);

    /**
     * 按作品更新所有订阅明细的状态。
     *
     * @param novelId 作品 ID
     * @param status  目标状态
     * @return 受影响行数
     */
    @Update("UPDATE pixiv_subscription_items SET status=#{status} WHERE novel_id=#{novelId} " +
            "AND (#{status} <> 'FAILED' OR status='IMPORTING')")
    int statusByNovel(@Param("novelId") long novelId, @Param("status") String status);

    /**
     * 按系列更新处于待处理或失败状态的订阅明细。
     *
     * @param seriesId 系列 ID
     * @param status   目标状态
     * @return 受影响行数
     */
    @Update("UPDATE pixiv_subscription_items SET status=#{status} WHERE series_id=#{seriesId} " +
            "AND status IN ('DISCOVERED','IMPORTING','FAILED') " +
            "AND subscription_id IN (SELECT id FROM pixiv_subscriptions WHERE scope='SERIES')")
    int statusBySeries(@Param("seriesId") long seriesId, @Param("status") String status);

    /**
     * 查询订阅明细，按发现时间倒序取前 200 条。
     *
     * @param subscriptionId 订阅主键
     * @return 订阅明细列表，无记录时返回空列表
     */
    @Select("SELECT * FROM pixiv_subscription_items WHERE subscription_id=#{subscriptionId} " +
            "ORDER BY discovered_at DESC LIMIT 200")
    List<PixivSubscriptionItem> list(@Param("subscriptionId") long subscriptionId);

    /**
     * 统计订阅下待处理（已发现或失败）的明细数量。
     *
     * @param subscriptionId 订阅主键
     * @return 待处理明细数量
     */
    @Select("SELECT COUNT(*) FROM pixiv_subscription_items WHERE subscription_id=#{subscriptionId} " +
            "AND status IN ('DISCOVERED','FAILED')")
    int pendingCount(@Param("subscriptionId") long subscriptionId);

    /**
     * 统计订阅下导入中的明细数量。
     *
     * @param subscriptionId 订阅主键
     * @return 导入中的明细数量
     */
    @Select("SELECT COUNT(*) FROM pixiv_subscription_items WHERE subscription_id=#{subscriptionId} " +
            "AND status='IMPORTING'")
    int importingCount(@Param("subscriptionId") long subscriptionId);
}
