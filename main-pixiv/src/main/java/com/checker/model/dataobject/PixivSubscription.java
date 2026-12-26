package com.checker.model.dataobject;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Pixiv 订阅实体，对应 {@code pixiv_subscriptions} 表。
 *
 * <p>订阅按 {@code next_poll_at} 到期轮询，可绑定收藏夹与系列。</p>
 */
@Data
@TableName("pixiv_subscriptions")
public class PixivSubscription {
    /** 订阅主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    /** 订阅范围，如搜索、作者、系列。 */
    private String scope;
    private String keyword;
    private String tags;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String searchOptions;
    /** 作者 Pixiv 用户 ID。 */
    private String authorId;
    private String authorName;
    /** 搜索目标类型。 */
    private String searchTarget;
    /** 绑定的系列 ID，可为空。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long seriesId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String seriesTitle;
    /** 轮询间隔（分钟）。 */
    private Integer intervalMinutes;
    /** 单次轮询的最大页数。 */
    private Integer maxPages;
    private Boolean enabled;
    /** 是否自动导入发现的作品。 */
    private Boolean autoImport;
    /** 首次扫描模式，如全部或仅新增。 */
    private String initialMode;
    /** 系列作品的导入模式。 */
    private String seriesImportMode;
    /** 首次扫描是否已完成。 */
    private Boolean initialScanDone;
    /** 目标收藏夹主键，可为空。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private Long collectionId;
    /** 下次轮询时间。 */
    private LocalDateTime nextPollAt;
    private LocalDateTime lastPollAt;
    /** 最近一次成功轮询时间。 */
    private LocalDateTime lastSuccessAt;
    private String lastError;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
