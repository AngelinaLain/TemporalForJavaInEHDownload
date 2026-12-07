package com.checker.dao;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.checker.model.dataobject.PixivSubscription;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * Pixiv 订阅表的数据访问接口，支持到期订阅的抢占与轮询结果登记。
 */
@Mapper
public interface PixivSubscriptionMapper extends BaseMapper<PixivSubscription> {
    /**
     * 加锁选取下一条到期订阅。
     *
     * @return 到期订阅，没有到期订阅时返回 {@code null}
     */
    @Select("SELECT * FROM pixiv_subscriptions WHERE enabled=TRUE AND next_poll_at<=NOW(3) " +
            "ORDER BY next_poll_at,id LIMIT 1 FOR UPDATE SKIP LOCKED")
    PixivSubscription lockNextDue();

    @Update("UPDATE pixiv_subscriptions SET next_poll_at=DATE_ADD(NOW(3), INTERVAL interval_minutes MINUTE), " +
            "last_poll_at=NOW(3) WHERE id=#{id}")
    /**
     * 抢占订阅，按轮询间隔推迟下次轮询时间。
     *
     * @param id 订阅主键
     * @return 受影响行数
     */
    int claim(@Param("id") long id);

    @Update("UPDATE pixiv_subscriptions SET last_success_at=NOW(3), last_error=NULL, " +
            "initial_scan_done=TRUE WHERE id=#{id}")
    /**
     * 登记订阅轮询成功，清除错误并标记首次扫描完成。
     *
     * @param id 订阅主键
     * @return 受影响行数
     */
    int succeeded(@Param("id") long id);

    @Update("UPDATE pixiv_subscriptions SET last_error=#{error} WHERE id=#{id}")
    /**
     * 登记订阅轮询失败的错误信息。
     *
     * @param id    订阅主键
     * @param error 错误信息
     * @return 受影响行数
     */
    int failed(@Param("id") long id, @Param("error") String error);
}
