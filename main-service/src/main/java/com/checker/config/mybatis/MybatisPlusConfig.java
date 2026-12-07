package com.checker.config.mybatis;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.injector.ISqlInjector;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 为数据库访问启用分页，并注册画廊批量插入所需的扩展方法。
 */
@Configuration
public class MybatisPlusConfig {

    /**
     * 启用 MySQL 分页拦截，把分页查询转换为数据库侧的分页语句。
     *
     * @return 已注册 MySQL 分页拦截器的插件实例
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }

    /**
     * 注册批量插入扩展，使画廊数据接口可以一次写入多条记录。
     *
     * @return 注册了批量插入方法的 SQL 注入器
     */
    @Bean
    public ISqlInjector batchSqlInjector() {
        return new BatchSqlInjector();
    }
}
