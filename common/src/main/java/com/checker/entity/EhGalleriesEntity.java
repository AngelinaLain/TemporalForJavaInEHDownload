package com.checker.entity;


import com.baomidou.mybatisplus.annotation.*;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.io.Serializable;
import java.util.Date;
import java.util.List;

/**
 * 保存一条画廊的来源信息、下载状态、归档位置及 Komga 关联，是各处理阶段共用的数据库记录。
 */
@Data // 自动生成 get/set/toString
@TableName(value = "eh_galleries", autoResultMap = true)
@JsonIgnoreProperties(ignoreUnknown = true)
public class EhGalleriesEntity implements Serializable {

    /**
     * 画廊ID，唯一
     */
    @TableId(value = "gid", type = IdType.INPUT)
    private Long gid;

    /**
     * 画廊Token
     */
    private String token;

    /**
     * 原始完整标题
     */
    private String title;

    /**
     * EH gdata 返回的原始标题（通常为日文），用于跨汉化版本归组。
     */
    private String originalTitle;

    /** EH gdata 返回的页数。 */
    private Integer pageCount;

    /** EH gdata 返回的社区评分。 */
    private Double rating;

    /**
     * 基于原始标题与核心标签计算的 SHA-256 作品指纹。
     * 为空表示元数据不足，不能安全地自动去重。
     */
    private String dedupeKey;

    /** 宽松候选召回键；同键记录仍需经过多信号评分，不能直接认定重复。 */
    private String candidateKey;

    /**
     * 同一作品中被选为首选版本的 GID；为空代表该记录是首选版本。
     */
    private Long duplicateOfGid;

    /** 自动归组的置信度（0-100）。 */
    private Integer dedupeConfidence;

    /** 当前首选版本与该记录之间的自动匹配分数（0-100）。 */
    private Integer dedupeMatchScore;

    /** 自动匹配的可解释理由，供前端和人工复核。 */
    private String dedupeMatchReason;

    /** 生成候选键和匹配结果时使用的算法版本。 */
    private Integer dedupeAlgorithmVersion;

    // 本组访问器显式声明，避免部分 IDE 未刷新 Lombok 索引时误报“无法解析方法”。
    /**
     * 返回用于去重匹配的候选键。
     *
     * @return 候选键
     */
    public String getCandidateKey() {
        return candidateKey;
    }

    /**
     * 设置用于去重匹配的候选键。
     *
     * @param candidateKey 候选键
     */
    public void setCandidateKey(String candidateKey) {
        this.candidateKey = candidateKey;
    }

    /**
     * 返回当前首选版本与该记录之间的自动匹配分数。
     *
     * @return 匹配分数（0-100），未计算时为空
     */
    public Integer getDedupeMatchScore() {
        return dedupeMatchScore;
    }

    /**
     * 设置自动匹配分数。
     *
     * @param dedupeMatchScore 匹配分数（0-100）
     */
    public void setDedupeMatchScore(Integer dedupeMatchScore) {
        this.dedupeMatchScore = dedupeMatchScore;
    }

    /**
     * 返回自动匹配的可解释理由。
     *
     * @return 匹配理由，供前端展示和人工复核
     */
    public String getDedupeMatchReason() {
        return dedupeMatchReason;
    }

    /**
     * 设置自动匹配的可解释理由。
     *
     * @param dedupeMatchReason 匹配理由
     */
    public void setDedupeMatchReason(String dedupeMatchReason) {
        this.dedupeMatchReason = dedupeMatchReason;
    }

    /**
     * 返回生成候选键和匹配结果时使用的算法版本。
     *
     * @return 算法版本号
     */
    public Integer getDedupeAlgorithmVersion() {
        return dedupeAlgorithmVersion;
    }

    /**
     * 设置去重算法版本。
     *
     * @param dedupeAlgorithmVersion 算法版本号
     */
    public void setDedupeAlgorithmVersion(Integer dedupeAlgorithmVersion) {
        this.dedupeAlgorithmVersion = dedupeAlgorithmVersion;
    }

    /**
     * 清理后的安全文件名
     */
    private String filename;

    /** 相对于 Komga 图库根目录的系列子目录，用于定位本地或群晖归档。 */
    private String storagePath;

    /** 上次写入 ComicInfo.xml 的合集、名称和顺序摘要，用于判断是否需要重新同步。 */
    private String seriesSyncSignature;

    /** 新系列归档发布后待清理的旧文件位置，失败时保留以便后续继续清理。 */
    @JsonIgnore // 仅在数据库保存清理进度，不传给工作流或前端，避免泄露内部记录并增大消息。
    private String seriesCleanupPath;
    @JsonIgnore
    private String seriesCleanupFilename;

    /**
     * 画廊直达链接
     */
    private String galleryUrl;

    /**
     * 使用的搜索关键词
     */
    private String searchQuery;

    /**
     * 抓取时间
     */
    @TableField(fill = FieldFill.INSERT)
    private Date crawledAt;

    /**
     * 下载任务状态
     */
    private String downloadStatus;

    /**
     * 抓取该画廊时爬取的总页数
     */
    @TableField("_trace_pages_crawled")
    private Integer tracePagesCrawled;

    /**
     * 爬虫停止的原因
     */
    @TableField("_trace_stop_reason")
    private String traceStopReason;

    /**
     * 最后的翻页游标
     */
    @TableField("_trace_last_next_cursor")
    private String traceLastNextCursor;

    /**
     * 请求URL链条
     */
    @TableField("_trace_request_url_chain")
    private String traceRequestUrlChain;

    /**
     * 网页首页Title
     */
    @TableField("_trace_first_page_title")
    private String traceFirstPageTitle;

    /**
     * 单页详细抓取追踪 (JSON格式)
     */
    @TableField(value = "_trace_page_trace", typeHandler = JacksonTypeHandler.class)
    private Object tracePageTrace;

    @TableField(value = "tags", typeHandler = JacksonTypeHandler.class)
    private List<String> tags;

    /**
     * Komga 中的书籍 ID (用于记录是否成功推送到 Komga)
     */
    private String komgaBookId;

    /** Komga 入库确认累计查询次数。 */
    private Integer komgaConfirmationAttempts = 0;

    /** 最近一次 Komga 入库确认时间。 */
    private Date komgaLastConfirmationAt;

    /** 最近一次 Komga 入库确认原因或错误信息。 */
    private String komgaConfirmationReason;

    /** 最近一次确认返回的候选 BookID，逗号分隔，仅供人工复核展示。 */
    private String komgaCandidateBookIds;

    /**
     * 文件大小
     */
    private Double fileSizeMb;

    /**
     * 本地下载已完成的字节数（用于前端展示下载进度）。
     */
    private Long downloadedBytes;

    /**
     * AI 生成的内容概述（中文，约 150 字）
     */
    private String summary;

    /**
     * 记录最后更新时间，供 Komga 增量同步（时间戳比对）使用。
     * 由 MetaObjectHandler 自动填充，数据库侧亦有 ON UPDATE CURRENT_TIMESTAMP 兜底。
     */
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private Date updatedAt;
}
