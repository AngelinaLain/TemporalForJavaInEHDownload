package com.checker.shared;

/**
 * 列出画廊从待下载、下载中到入库或失败的各个状态，并提供数据库使用的中文名称。
 */
public enum DownloadStatus {
    /** 尚未开始下载。 */
    PENDING("未下载"),
    /** 正在下载。 */
    DOWNLOADING("下载中"),
    /** 已下载完成，尚未入库。 */
    DOWNLOADED("已下载"),
    /** 等待 Komga 扫描入库。 */
    WAITING_KOMGA("等待 Komga"),
    /** 下载不完整。 */
    PARTIAL("不完整"),
    /** 下载失败。 */
    DOWNLOAD_FAILED("下载失败"),
    /** Komga 入库失败。 */
    KOMGA_IMPORT_FAILED("Komga 入库失败"),
    /** 已入库完成。 */
    IMPORTED("已入库"),
    /** 等待人工去重审核。 */
    REVIEW_REQUIRED("待去重审核"),
    /** 被规则阻断。 */
    BLOCKED("阻断"),
    /** 已忽略。 */
    IGNORED("已忽略");

    private final String value;

    DownloadStatus(String value) {
        this.value = value;
    }

    /**
     * 获取状态的中文文本值
     *
     * @return 状态中文描述
     */
    public String getValue() {
        return value;
    }
}
