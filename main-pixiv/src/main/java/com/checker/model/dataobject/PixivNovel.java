package com.checker.model.dataobject;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Pixiv 作品实体，对应 {@code pixiv_novels} 表。
 *
 * <p>同时保存归档路径与 Komga 书籍 ID，用于导入状态追踪。</p>
 */
@Data
@TableName("pixiv_novels")
public class PixivNovel {
    /** 主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** Pixiv 作品 ID。 */
    private Long novelId;
    /** 所属系列 ID，无系列时为空。 */
    private Long seriesId;
    private String seriesTitle;
    /** 作品在系列内的序号。 */
    private Integer seriesOrder;
    private String title;
    /** 作者 Pixiv 用户 ID。 */
    private String authorId;
    private String authorName;
    private String caption;
    private String tags;
    private String details;
    @TableField(exist = false)
    private Boolean matched;
    /** 正文长度（字符数）。 */
    private Integer textLength;
    /** 封面图片 URL。 */
    private String coverUrl;
    /** 导入状态。 */
    private String status;
    /** EPUB 归档文件的本地路径。 */
    private String archivePath;
    /** 对应的 Komga 书籍 ID，未导入时为空。 */
    private String komgaBookId;
    private String lastError;
    /** 失败请求的原始参数。旧记录没有模式，单篇请求不带系列 ID。 */
    private String retryMode;
    private Long retrySeriesId;
    private Long retryCollectionId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    /** Pixiv 作品页面 URL，非表字段。 */
    @TableField(exist = false)
    private String sourceUrl;
    /** Komga 阅读页 URL，非表字段。 */
    @TableField(exist = false)
    private String komgaUrl;
    /** 所属收藏夹名称列表，非表字段。 */
    @TableField(exist = false)
    private List<String> collectionNames;
}
