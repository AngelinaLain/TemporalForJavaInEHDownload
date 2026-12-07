package com.checker.shared;

/**
 * 集中定义工作流可识别的错误类型，帮助区分可重试故障和需要人工处理的问题。
 */
public enum ErrorType {
    /**
     * 邮件发送失败
     */
    EMAIL_SEND_FAILED,
    /**
     * Komga元数据补丁失败
     */
    KOMGA_METADATA_PATCH_FAILED,
    /**
     * Komga元数据补丁异常
     */
    KOMGA_METADATA_PATCH_EXCEPTION,
    /**
     * Komga 扫描触发或查询失败
     */
    KOMGA_SCAN_FAILED,
    /**
     * Synology创建失败
     */
    SYNOLOGY_CREATE_FAILED,
    /**
     * Synology验证失败
     */
    SYNOLOGY_AUTH_FAILED,
    /**
     * Synology API错误
     */
    SYNOLOGY_API_ERROR,
    /**
     * 网络错误
     */
    NETWORK_ERROR,
    /**
     * 配额超出了
     */
    QUOTA_EXCEEDED,
    /**
     * IP禁止
     */
    IP_BANNED,
    /**
     * 存档链接提取失败
     */
    ARCHIVE_LINK_EXTRACT_FAILED,
    /**
     * 已获取的临时下载直链过期。应跳过对同一 URL 的连接级重试，回到工作流重新提取直链。
     */
    DOWNLOAD_URL_EXPIRED,
    /**
     * Cookie 已失效，需人工介入更新，不应自动重试
     */
    COOKIE_EXPIRED,
    /**
     * 群晖下载错误（伪装小文件或任务异常）
     */
    SYNOLOGY_DOWNLOAD_ERROR;

    /**
     * 返回枚举名作为对外错误码。
     *
     * @return 错误码，与枚举常量名一致
     */
    public String getCode() {
        return name();
    }
}
