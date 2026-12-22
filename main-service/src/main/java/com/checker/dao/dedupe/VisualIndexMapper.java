package com.checker.dao.dedupe;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.checker.model.dataobject.dedupe.VisualIndexEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface VisualIndexMapper extends BaseMapper<VisualIndexEntity> {
    @Insert("""
        INSERT INTO eh_gallery_visual_index
        (gid,algorithm_version,backend,dino_version,clip_version,labels,sample_count,complete,warning)
        VALUES (#{gid},#{algorithmVersion},#{backend},#{dinoVersion},#{clipVersion},#{labels},#{sampleCount},#{complete},#{warning})
        ON DUPLICATE KEY UPDATE algorithm_version=#{algorithmVersion}, backend=#{backend},
        dino_version=#{dinoVersion}, clip_version=#{clipVersion}, labels=#{labels}, sample_count=#{sampleCount},
        complete=#{complete}, warning=#{warning}
        """)
    int publish(VisualIndexEntity index);
}
