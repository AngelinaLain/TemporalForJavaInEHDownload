package com.checker.model.vo.komga;

import lombok.Builder;
import lombok.Value;

import java.util.Date;

/**
 * Komga 入库复核列表项，返回画廊的入库状态、关联书籍与确认记录。
 *
 * <p>该对象只承载页面展示所需字段，不携带画廊访问凭据。</p>
 */
@Value
@Builder
public class KomgaImportReviewItem {
    /** 画廊 GID。 */
    Long gid;
    /** 画廊标题。 */
    String title;
    /** 归档文件名。 */
    String filename;
    /** 画廊详情页地址。 */
    String galleryUrl;
    /** 当前下载与入库状态。 */
    String downloadStatus;
    /** Komga 书籍 ID，尚未确认时为空。 */
    String komgaBookId;
    /** 已执行的 Komga 入库确认次数。 */
    Integer confirmationAttempts;
    /** 最近一次入库确认时间。 */
    Date lastConfirmationAt;
    /** 最近一次入库确认的结果说明。 */
    String confirmationReason;
    /** Komga 搜索命中的候选书籍 ID 列表。 */
    String candidateBookIds;
}
