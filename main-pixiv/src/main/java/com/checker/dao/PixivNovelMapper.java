package com.checker.dao;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.checker.model.dataobject.PixivNovel;
import org.apache.ibatis.annotations.Mapper;

/**
 * Pixiv 作品表的数据访问接口，通用增删改查由 MyBatis-Plus 提供。
 */
@Mapper
public interface PixivNovelMapper extends BaseMapper<PixivNovel> { }
