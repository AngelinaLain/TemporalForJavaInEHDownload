package com.checker.dao;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.checker.model.dataobject.PixivSubscription;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface PixivSubscriptionMapper extends BaseMapper<PixivSubscription> {
    @Select("SELECT * FROM pixiv_subscriptions WHERE enabled=TRUE AND next_poll_at<=NOW(3) " +
            "ORDER BY next_poll_at,id LIMIT 1 FOR UPDATE SKIP LOCKED")
    PixivSubscription lockNextDue();

    @Update("UPDATE pixiv_subscriptions SET next_poll_at=DATE_ADD(NOW(3), INTERVAL interval_minutes MINUTE), " +
            "last_poll_at=NOW(3) WHERE id=#{id}")
    int claim(@Param("id") long id);

    @Update("UPDATE pixiv_subscriptions SET last_success_at=NOW(3), last_error=NULL, " +
            "initial_scan_done=TRUE WHERE id=#{id}")
    int succeeded(@Param("id") long id);

    @Update("UPDATE pixiv_subscriptions SET last_error=#{error} WHERE id=#{id}")
    int failed(@Param("id") long id, @Param("error") String error);
}
