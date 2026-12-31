package com.checker.web.ai;

import com.checker.service.content.ComicBenchmarks;
import com.checker.service.content.ComicEvidence;
import com.checker.service.content.ComicTaskQueries;
import com.checker.shared.Result;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Set;

/** 管理模型上传、运行配置与节点能力。 */
@RestController
@RequestMapping("/api/comic-content")
@RequiredArgsConstructor
public class ComicModelController extends ComicController {
    private final ComicBenchmarks benchmarks;
    private final ComicEvidence evidence;
    private final ComicTaskQueries tasks;

    @PostMapping("/runtime/models/upload")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> uploadModel(@RequestBody JsonNode request) {
        if(!request.isObject() || !Set.of("begin","chunk","finish","cancel").contains(request.path("op").asText())
                || !request.path("name").asText("").matches("[A-Za-z0-9][A-Za-z0-9._-]{0,85}\\.gguf")
                || !request.path("sha256").asText("").matches("[a-f0-9]{64}")
                || request.path("size").asLong()<1024 || request.path("size").asLong()>32L*1024*1024*1024
                || request.path("data").asText("").length()>4194304)
            return Result.error(400,"GGUF 文件名、大小、摘要或分片参数无效");
        if("finish".equals(request.path("op").asText()) && tasks.analysisBusy())
            return Result.error(409,"有分析任务，请等队列空闲后续传完成安装");
        try { return Result.success(evidence.uploadModel(request)); }
        catch(RestClientResponseException ex) {
            return switch(ex.getStatusCode().value()) {
                case 409 -> Result.error(409,"节点忙、同名模型已存在或分片位置变化，请刷新后检查");
                case 422 -> Result.error(422,"GGUF 格式、文件大小或 SHA-256 校验失败");
                case 507 -> Result.error(507,"节点存储空间不足");
                default -> Result.error(503,"模型上传暂不可用，请重新选择同一文件续传");
            };
        } catch(RestClientException unavailable) { return Result.error(503,"节点不可用，请稍后续传"); }
    }

    @GetMapping("/runtime")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> runtime() {
        try { return Result.success(evidence.runtime(null)); }
        catch(RestClientException ex) { return Result.error(503,"无法读取运行配置，请确认内网 Image AI 已升级到 1.6"); }
    }

    @PostMapping("/runtime")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> configure(@RequestBody JsonNode change) {
        if(benchmarks.busy()) return Result.error(409,"请等待模型评测完成或取消未执行项");
        if(change==null || !change.path("config").isObject() || !change.path("revision").isTextual())
            return Result.error(400,"运行配置不完整");
        if (tasks.running()) return Result.error(409,"有漫画任务正在运行，请等当前任务完成再应用");
        try { return Result.success(evidence.runtime(change)); }
        catch(RestClientResponseException ex) {
            return switch(ex.getStatusCode().value()) {
                case 409 -> Result.error(409,"节点正忙或配置已变化，请刷新后重试");
                case 400,422 -> Result.error(422,"设备、模型或参数不可用，请刷新后重新选择");
                default -> Result.error(503,"切换失败，请检查节点内存、模型和配置目录");
            };
        } catch(RestClientException unavailable) { return Result.error(503,"无法确认设置结果，请刷新运行状态"); }
    }

    @GetMapping("/capabilities")
    public Result<?> capabilities() {
        try { return Result.success(evidence.capabilities()); }
        catch(RuntimeException ex) { return Result.error(503,"本地模型服务不可用"); }
    }
}
