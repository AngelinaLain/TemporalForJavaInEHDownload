package com.checker.model.dto.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 保存一封批次汇总邮件需要的有限信息，不把画廊 token、归档路径或抓取追踪传入通知。
 * 带版本前缀的 JSON 仍通过原来的字符串活动参数传递，旧版纯文本通知继续兼容。
 *
 * @param flowName 产生该报告的工作流名称
 * @param discovered 本轮发现的画廊数量
 * @param planned 计划处理的画廊数量
 * @param started 实际开始处理的画廊数量
 * @param stoppedByFatalError 是否因致命错误提前停止
 * @param startedAt 批次开始时间，Unix 毫秒时间戳
 * @param finishedAt 批次结束时间，Unix 毫秒时间戳
 * @param workflowId 工作流 ID，可为空
 * @param runId 本次运行 ID，可为空
 * @param statusCounts 各下载状态对应的画廊数量
 * @param totalGalleries 画廊总数，可能大于邮件中展示的明细数量
 * @param omittedGalleries 因超出展示上限而未列出的画廊数量
 * @param galleries 邮件中展示的画廊明细，最多三十条
 */
public record BatchEmailPayload(String flowName, int discovered, int planned, int started,
                                boolean stoppedByFatalError, long startedAt, long finishedAt,
                                String workflowId, String runId, Map<String, Integer> statusCounts,
                                int totalGalleries, int omittedGalleries, List<Gallery> galleries) {
    public static final String PREFIX = "GI_NOTIFICATION_V1:";
    private static final ObjectMapper JSON = new ObjectMapper();

    public BatchEmailPayload {
        // 固定字段顺序和集合内容，调用方后续修改原集合不会改变已经生成的报告。
        statusCounts = statusCounts == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(statusCounts));
        galleries = galleries == null ? List.of() : List.copyOf(galleries);
    }

    /**
     * 将本轮已确定的数据编码为通知正文，不读取数据库、网络或本机时间。
     *
     * @return 带版本前缀的 JSON 通知正文
     * @throws IllegalStateException 序列化通知内容失败时抛出
     */
    public String encode() {
        try {
            return PREFIX + JSON.writeValueAsString(this);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("批次邮件内容编码失败", exception);
        }
    }

    /**
     * 解码新版汇总正文；调用方可在内容为旧文本时沿用普通通知模板。
     *
     * @param content 通知正文
     * @return 解码后的批次邮件内容
     * @throws IllegalArgumentException 内容不带版本前缀、为空或格式不正确时抛出
     */
    public static BatchEmailPayload decode(String content) {
        if (content == null || !content.startsWith(PREFIX)) {
            throw new IllegalArgumentException("不是新版批次邮件内容");
        }
        try {
            BatchEmailPayload payload = JSON.readValue(content.substring(PREFIX.length()), BatchEmailPayload.class);
            if (payload == null) throw new IllegalArgumentException("批次邮件内容不能为空");
            return payload;
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("批次邮件内容格式不正确", exception);
        }
    }

    /**
     * 只保留邮件展示所需的画廊概况；完整统计不受最多展示三十条明细的限制。
     *
     * @param gid 画廊 GID
     * @param title 画廊标题
     * @param originalTitle 画廊原标题，可为空
     * @param status 最终下载状态
     * @param pageCount 页数，未知时为空
     * @param rating 评分，未知时为空
     * @param fileSizeMb 归档文件大小，单位 MB，未知时为空
     * @param duplicateOfGid 判定为重复时指向的画廊 GID，否则为空
     * @param confirmationAttempts Komga 确认尝试次数，可为空
     * @param reason 状态说明或失败原因，可为空
     * @param komgaBookId 对应 Komga 书籍 ID，可为空
     */
    public record Gallery(Long gid, String title, String originalTitle, String status,
                          Integer pageCount, Double rating, Double fileSizeMb, Long duplicateOfGid,
                          Integer confirmationAttempts, String reason, String komgaBookId) {
    }
}
