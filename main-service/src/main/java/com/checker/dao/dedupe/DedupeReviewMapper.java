package com.checker.dao.dedupe;

import com.checker.model.dataobject.dedupe.DedupeReviewEntity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 读写疑似重复画廊的审核记录，并为人工确认提供行锁，避免并发覆盖结论。
 */
@Mapper
public interface DedupeReviewMapper extends BaseMapper<DedupeReviewEntity> {

    /**
     * 新增待审核的候选画廊对；同一对已有记录时保留原记录，避免重试覆盖人工结论。
     *
     * @param candidateKey            候选组键
     * @param leftGid                 左侧画廊 GID
     * @param rightGid                右侧画廊 GID
     * @param score                   标题匹配得分
     * @param reason                  匹配原因
     * @param visualSimilarity        视觉相似度，可为空
     * @param visualMatchedPages      视觉匹配页数，可为空
     * @param visualCoverage          视觉采样覆盖率，可为空
     * @param visualOrderConsistency  视觉页序一致性，可为空
     * @param visualRecommendedGid    视觉推荐保留的画廊 GID，可为空
     * @param visualQualityDelta      视觉质量差值，可为空
     * @param visualReason            视觉判断说明，可为空
     * @param visualAlgorithmVersion  视觉算法版本，可为空
     * @param recommendedGid          最终推荐保留的画廊 GID，可为空
     * @return 受影响的行数，重复候选对时为 0
     */
    @Insert("INSERT INTO eh_dedupe_reviews " +
            "(candidate_key, left_gid, right_gid, match_score, match_reason, " +
            "visual_similarity, visual_matched_pages, visual_sample_coverage, visual_order_consistency, " +
            "visual_recommended_gid, visual_quality_delta, visual_reason, visual_algorithm_version, " +
            "recommended_gid, decision) " +
            "VALUES (#{candidateKey}, #{leftGid}, #{rightGid}, #{score}, #{reason}, " +
            "#{visualSimilarity}, #{visualMatchedPages}, #{visualCoverage}, #{visualOrderConsistency}, " +
            "#{visualRecommendedGid}, #{visualQualityDelta}, #{visualReason}, #{visualAlgorithmVersion}, " +
            "#{recommendedGid}, 'PENDING') " +
            "ON DUPLICATE KEY UPDATE candidate_key = VALUES(candidate_key)")
    int insertPending(@Param("candidateKey") String candidateKey,
                      @Param("leftGid") Long leftGid,
                      @Param("rightGid") Long rightGid,
                      @Param("score") int score,
                      @Param("reason") String reason,
                      @Param("visualSimilarity") Integer visualSimilarity,
                      @Param("visualMatchedPages") Integer visualMatchedPages,
                      @Param("visualCoverage") Integer visualCoverage,
                      @Param("visualOrderConsistency") Integer visualOrderConsistency,
                      @Param("visualRecommendedGid") Long visualRecommendedGid,
                      @Param("visualQualityDelta") Integer visualQualityDelta,
                      @Param("visualReason") String visualReason,
                      @Param("visualAlgorithmVersion") Integer visualAlgorithmVersion,
                      @Param("recommendedGid") Long recommendedGid);

    /**
     * 读取并锁住指定审核记录，让同一条人工决策在事务中串行处理。
     *
     * @param id 审核记录主键
     * @return 审核记录；不存在时返回 {@code null}
     */
    @Select("SELECT * FROM eh_dedupe_reviews WHERE id = #{id} FOR UPDATE")
    DedupeReviewEntity selectByIdForUpdate(@Param("id") Long id);
}
