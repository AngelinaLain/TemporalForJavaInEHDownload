package com.checker.model.vo.notification;

import java.util.List;

/**
 * 通知邮件视图对象，保存邮件渲染所需的脱敏数据。
 *
 * <p>为避免敏感信息外泄，该对象不携带下载令牌、服务凭据或整个画廊实体；
 * 所有集合字段在构造时都会做不可变复制并过滤空元素，方便异步发送。</p>
 *
 * @param subject          邮件主题
 * @param category         通知类别，例如“批次报告”“任务通知”“通知测试”
 * @param level            通知级别，取值为 info、success、warning 或 danger，决定邮件配色
 * @param summary          邮件摘要，用于预览和正文开头的概述
 * @param generatedAt      生成时间（已格式化为展示文本）
 * @param duration         本次执行耗时（已格式化为展示文本），未知时为空串
 * @param workflowId       Temporal 工作流 ID
 * @param runId            Temporal 运行 ID
 * @param metrics          指标列表，最多展示六项
 * @param statuses         画廊状态统计列表
 * @param galleries        画廊明细列表，最多展示三十条
 * @param omittedGalleries 因数量限制被省略的画廊数量
 * @param notices          提示与核对建议
 * @param links            相关操作入口链接
 * @param detail           详情文本，保留触发时的原始描述或统计口径说明
 */
public record NotificationEmail(String subject, String category, String level, String summary,
                                String generatedAt, String duration, String workflowId, String runId,
                                List<Metric> metrics, List<StatusCount> statuses, List<Gallery> galleries,
                                int omittedGalleries, List<String> notices, List<Link> links, String detail) {
    /**
     * 紧凑构造器：统一处理集合字段与省略数量，确保实例不可变且数值非负。
     */
    public NotificationEmail {
        metrics = immutable(metrics);
        statuses = immutable(statuses);
        galleries = immutable(galleries);
        notices = immutable(notices);
        links = immutable(links);
        omittedGalleries = Math.max(0, omittedGalleries);
    }

    /**
     * 忽略空元素并复制集合，避免异步发送时原始列表被其他线程修改。
     *
     * @param values 原始集合，允许为 {@code null}
     * @param <T>    集合元素类型
     * @return 不可变副本；入参为空时返回空列表
     */
    private static <T> List<T> immutable(List<T> values) {
        return values == null ? List.of() : values.stream().filter(value -> value != null).toList();
    }

    /**
     * 邮件中的单个指标项。
     *
     * @param label 指标名称
     * @param value 指标取值（已转为展示文本）
     */
    public record Metric(String label, String value) { }

    /**
     * 邮件中的单个状态统计项。
     *
     * @param label 状态名称
     * @param count 该状态下的画廊数量
     * @param level 展示级别，取值为 info、success、warning 或 danger
     */
    public record StatusCount(String label, int count, String level) { }

    /**
     * 邮件中的单条画廊明细。
     *
     * @param gid           画廊 GID
     * @param title         画廊标题
     * @param originalTitle 画廊原始语言标题
     * @param status        当前下载或入库状态
     * @param level         展示级别，取值为 info、success、warning 或 danger
     * @param facts         关键事实摘要，例如文件大小、入库位置
     * @param reason        状态原因或失败说明
     * @param url           画廊详情链接
     */
    public record Gallery(Long gid, String title, String originalTitle, String status, String level,
                          String facts, String reason, String url) { }

    /**
     * 邮件中的操作入口链接。
     *
     * @param label 链接名称
     * @param url   链接地址
     */
    public record Link(String label, String url) { }
}
