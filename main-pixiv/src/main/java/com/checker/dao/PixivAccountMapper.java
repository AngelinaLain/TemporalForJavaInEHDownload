package com.checker.dao;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.checker.model.dataobject.PixivAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Param;
import java.time.LocalDateTime;

/**
 * Pixiv 账号表的数据访问接口，提供账号选取、使用登记与状态流转。
 */
@Mapper
public interface PixivAccountMapper extends BaseMapper<PixivAccount> {

    /**
     * 加锁选取下一个可用账号，按优先级与最近使用时间排序。
     *
     * @return 可用账号，没有可用账号时返回 {@code null}
     */
    @Select("SELECT * FROM pixiv_accounts WHERE (status = 'ACTIVE' OR (status = 'RATE_LIMITED' AND cooldown_until < NOW(3))) " +
            "AND (cooldown_until IS NULL OR cooldown_until < NOW(3)) ORDER BY priority, COALESCE(last_used_at, '1970-01-01'), id LIMIT 1 FOR UPDATE SKIP LOCKED")
    PixivAccount lockNextAvailable();

    /**
     * 登记账号被选中一次，刷新最近使用时间并累加请求数。
     *
     * @param id 账号主键
     * @return 受影响行数
     */
    @Update("UPDATE pixiv_accounts SET last_used_at = NOW(3), total_requests = total_requests + 1, " +
            "status = 'ACTIVE', cooldown_until = NULL WHERE id = #{id}")
    int recordSelection(@Param("id") long id);

    /**
     * 将账号标记为限流状态并记录冷却截止时间与错误信息。
     *
     * @param id    账号主键
     * @param until 冷却截止时间
     * @param error 最近一次错误信息
     * @return 受影响行数
     */
    @Update("UPDATE pixiv_accounts SET status = 'RATE_LIMITED', cooldown_until = #{until}, last_error = #{error} WHERE id = #{id}")
    int rateLimit(@Param("id") long id, @Param("until") LocalDateTime until, @Param("error") String error);

    /**
     * 将账号标记为过期状态并记录错误信息。
     *
     * @param id    账号主键
     * @param error 最近一次错误信息
     * @return 受影响行数
     */
    @Update("UPDATE pixiv_accounts SET status = 'EXPIRED', last_error = #{error} WHERE id = #{id}")
    int expire(@Param("id") long id, @Param("error") String error);
}
