package com.checker.shared;

/**
 * 集中保存跨服务共用的任务队列名称和源站接口地址，保证工作流与执行节点使用同一约定。
 */
public final class Constants {

    // ─── Temporal ────────────────────────────────────────────────
    /** 主下载工作流的 Temporal 任务队列名称。 */
    public static final String TASK_QUEUE = "EHDownloadTaskQueue";
    /** 抓取服务的 Temporal 任务队列名称。 */
    public static final String SCRAPER_TASK_QUEUE = "EH_SCRAPER_TASK_QUEUE";
    /** AI 服务的 Temporal 任务队列名称。 */
    public static final String AI_TASK_QUEUE = "EH_TASK_QUEUE";

    // ─── EHentai URLs ───────────────────────────────────────────
    /** EHentai 站点根地址。 */
    public static final String EHENTAI_BASE_URL = "https://e-hentai.org/";
    /** EHentai 画廊元数据 API 地址。 */
    public static final String EHENTAI_API_URL = "https://api.e-hentai.org/api.php";
    /** EHentai 归档下载页地址。 */
    public static final String EHENTAI_ARCHIVER_URL = "https://e-hentai.org/archiver.php";

    // ─── Synology API 路径 ──────────────────────────────────────
    /** Synology 登录接口路径。 */
    public static final String SYNO_AUTH_PATH = "/webapi/auth.cgi";
    /** Synology Download Station 任务接口路径。 */
    public static final String SYNO_DOWNLOAD_TASK_PATH = "/webapi/DownloadStation/task.cgi";
    /** Synology 通用入口接口路径。 */
    public static final String SYNO_ENTRY_PATH = "/webapi/entry.cgi";

    // ─── Komga ──────────────────────────────────────────────────
    /** Komga 中用于接收导入结果的目标系列名称。 */
    public static final String KOMGA_TARGET_SERIES = "N8N_Update";

    private Constants() {}
}
