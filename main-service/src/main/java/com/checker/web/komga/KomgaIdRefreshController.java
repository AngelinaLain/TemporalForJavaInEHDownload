package com.checker.web.komga;

import com.checker.service.komga.KomgaIdRefreshService;
import com.checker.shared.Result;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.io.IOException;

/**
 * 提供数据库旧 Komga ID 的刷新入口、进度查询和停止任务接口，只有管理员可以操作。
 */
@RestController
@RequestMapping("/api/komga-id-refresh")
@Tag(name = "Komga 关联刷新", description = "按物理归档唯一匹配，更新数据库中的失效 Komga Book ID")
@PreAuthorize("hasRole('ADMIN')")
public class KomgaIdRefreshController {
    private final KomgaIdRefreshService service;

    /**
     * 注入 Komga ID 刷新服务。
     *
     * @param service Komga ID 刷新服务
     */
    public KomgaIdRefreshController(KomgaIdRefreshService service) { this.service = service; }

    /**
     * 接收可选 GID 范围并启动后台刷新，输入无效或已有任务运行时返回明确业务错误。
     *
     * @param request 可选的 GID 列表，为空时刷新全量
     * @return 任务信息；参数非法返回 400 错误，任务冲突返回 409 错误
     */
    @PostMapping
    public Result<Map<String, Object>> start(@RequestBody(required = false) RefreshRequest request) {
        try { return Result.success(service.start(request == null ? null : request.gids())); }
        catch (IllegalArgumentException invalid) { return Result.error(400, invalid.getMessage()); }
        catch (IllegalStateException conflict) { return Result.error(409, conflict.getMessage()); }
    }

    /**
     * 返回当前实例最近一次刷新任务的进度与有数量上限的结果明细。
     *
     * @return 任务进度与结果明细
     */
    @GetMapping("/status")
    public Result<Map<String, Object>> status() { return Result.success(service.status()); }

    /**
     * 按页面显示的任务 ID 请求停止；任务已更换时拒绝，避免旧页面误停新任务。
     *
     * @param request 页面持有的任务 ID
     * @return 取消结果；任务已更换时返回 409 错误
     */
    @PostMapping("/cancel")
    public Result<Map<String, Object>> cancel(@RequestBody(required = false) CancelRequest request) {
        try { return Result.success(service.cancel(request == null ? null : request.jobId())); }
        catch (IllegalStateException changed) { return Result.error(409, changed.getMessage()); }
    }

    /**
     * 启动刷新任务的请求参数。
     *
     * @param gids 需要刷新的画廊 GID 列表，为 null 时刷新全量
     */
    public record RefreshRequest(@JsonDeserialize(contentUsing = StrictGidDeserializer.class) List<Long> gids) {}
    /**
     * 取消刷新任务的请求参数。
     *
     * @param jobId 页面显示的任务 ID
     */
    public record CancelRequest(String jobId) {}

    /**
     * 严格读取 GID 整数，防止把小数自动截断后更新了另一条画廊。
     */
    public static final class StrictGidDeserializer extends JsonDeserializer<Long> {
        /**
         * 只接受整数形式的 GID，拒绝字符串、小数和溢出值，避免更新错误的画廊。
         *
         * @param parser  JSON 解析器
         * @param context 反序列化上下文
         * @return GID 数值
         * @throws IOException 读取输入流失败时抛出，非整数类型时抛出不匹配异常
         */
        @Override public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT)
                return context.reportInputMismatch(Long.class, "GID 必须使用整数 JSON 数值");
            return parser.getLongValue();
        }
    }
}
