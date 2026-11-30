package com.checker.dao;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.checker.model.dataobject.PixivAccount;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Param;
import java.time.LocalDateTime;

@Mapper
public interface PixivAccountMapper extends BaseMapper<PixivAccount> {
    @Select("SELECT * FROM pixiv_accounts WHERE (status = 'ACTIVE' OR (status = 'RATE_LIMITED' AND cooldown_until < NOW(3))) " +
            "AND (cooldown_until IS NULL OR cooldown_until < NOW(3)) ORDER BY priority, COALESCE(last_used_at, '1970-01-01'), id LIMIT 1 FOR UPDATE SKIP LOCKED")
    PixivAccount lockNextAvailable();

    @Update("UPDATE pixiv_accounts SET last_used_at = NOW(3), total_requests = total_requests + 1, " +
            "status = 'ACTIVE', cooldown_until = NULL WHERE id = #{id}")
    int recordSelection(@Param("id") long id);

    @Update("UPDATE pixiv_accounts SET status = 'RATE_LIMITED', cooldown_until = #{until}, last_error = #{error} WHERE id = #{id}")
    int rateLimit(@Param("id") long id, @Param("until") LocalDateTime until, @Param("error") String error);

    @Update("UPDATE pixiv_accounts SET status = 'EXPIRED', last_error = #{error} WHERE id = #{id}")
    int expire(@Param("id") long id, @Param("error") String error);
}
