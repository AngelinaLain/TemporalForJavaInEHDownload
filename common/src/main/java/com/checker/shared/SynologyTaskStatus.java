package com.checker.shared;

/**
 * 表示群晖下载任务的运行状态，供轮询逻辑区分等待、下载、完成和失败。
 */
public enum SynologyTaskStatus {

    /** 下载完成 / 做种中 / 已解压 */
    FINISHED("finished"),
    /** 下载出错 / 任务损坏 / 文件丢失 */
    ERROR("error"),
    /** 下载进行中 */
    DOWNLOADING("downloading"),
    /** 群晖 BT 做种中 */
    SEEDING("seeding"),
    /** 群晖已解压归档文件 */
    EXTRACTED("extracted"),
    /** 群晖任务损坏 */
    BROKEN("broken"),
    /** 群晖文件未找到 */
    FILE_NOT_FOUND("file_not_found");

    private final String value;

    SynologyTaskStatus(String value) {
        this.value = value;
    }

    /**
     * 返回群晖 API 使用的原始状态值。
     *
     * @return 状态值，如 {@code finished}
     */
    public String getValue() {
        return value;
    }

    /**
     * 根据群晖 API 返回的原始状态字符串匹配枚举。
     * 匹配规则为值相等（忽略大小写），未命中返回 null。
     *
     * @return 匹配到的状态；入参为空或没有匹配项时返回 {@code null}
     */
    public static SynologyTaskStatus fromApiStatus(String apiStatus) {
        if (apiStatus == null) return null;
        for (SynologyTaskStatus s : values()) {
            if (s.value.equalsIgnoreCase(apiStatus.trim())) {
                return s;
            }
        }
        return null;
    }

    /**
     * 判断该状态是否属于"已完成"类（下载成功可取文件）。
     *
     * @return 状态为 {@code finished}、{@code seeding} 或 {@code extracted} 时为 {@code true}
     */
    public boolean isCompleted() {
        return this == FINISHED || this == SEEDING || this == EXTRACTED;
    }

    /**
     * 判断该状态是否属于"出错"类（需要重试或放弃）。
     *
     * @return 状态为 {@code error}、{@code broken} 或 {@code file_not_found} 时为 {@code true}
     */
    public boolean isError() {
        return this == ERROR || this == BROKEN || this == FILE_NOT_FOUND;
    }
}
