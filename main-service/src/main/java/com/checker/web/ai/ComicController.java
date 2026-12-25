package com.checker.web.ai;

import com.checker.dao.catalog.EhGalleriesMapper;
import com.checker.service.content.*;
import com.checker.shared.Result;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/comic-content")
@RequiredArgsConstructor
public class ComicController {
    private final ComicQueue queue;
    private final ComicPages pages;
    private final ComicProfiles profiles;
    private final ComicBenchmarks benchmarks;

    @GetMapping("/{gid}/runs/{run}/metadata")
    public Result<?> profile(@PathVariable("gid") long gid,@PathVariable("run") String run) {
        return Result.success(profiles.read(gid,run,false));
    }

    @GetMapping("/{gid}/metadata")
    public Result<?> published(@PathVariable("gid") long gid,
                               @RequestParam(name="vectors",defaultValue="false") boolean vectors) {
        return Result.success(profiles.read(gid,null,vectors));
    }

    @GetMapping("/metadata/changes")
    public Result<?> metadataChanges(@RequestParam(name="after",defaultValue="0") long after,
                                     @RequestParam(name="size",defaultValue="100") int size) {
        return Result.success(profiles.changes(after,size));
    }

    @PostMapping("/{gid}/runs/{run}/vectors")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> rebuild(@PathVariable("gid") long gid,@PathVariable("run") String run) {
        var result=profiles.rebuild(gid,run);
        metadata.updateVectors(gid,run,result.toString());
        result.remove("embeddings");
        return Result.success(result);
    }

    @GetMapping("/{gid}/runs/{run}")
    public Result<?> overview(@PathVariable("gid") long gid,@PathVariable("run") String run) {
        return Result.success(pages.overview(gid,run));
    }

    @GetMapping("/{gid}/runs/{run}/pages/{page}")
    public Result<?> detail(@PathVariable("gid") long gid,@PathVariable("run") String run,@PathVariable("page") int page) {
        return Result.success(pages.detail(gid,run,page));
    }

    @PostMapping("/{gid}/corrections")
    public Result<Integer> correct(@PathVariable("gid") long gid,@RequestBody ComicPages.Correction request) {
        return Result.success(pages.correct(gid,request));
    }

    private final ComicEvidence evidence;
    private final ComicMetadata metadata;
    private final ComicArchive archive;
    private final EhGalleriesMapper galleries;
    private final JdbcTemplate db;
    private final ComicPromptService prompts;

    public record Start(List<Long> gids,Integer history,String mode,String lang,String direction,boolean retry,
                        Integer promptVersion,Integer algorithm,String orientation) {
        int version(){ return algorithm==null ? 1 : algorithm; }
        String layout(){ return orientation==null ? "auto" : orientation; }
    }

    @PostMapping("/jobs")
    public Result<Integer> start(@RequestBody Start request) {
        if(request.mode==null || request.lang==null || request.direction==null) return Result.error(400,"缺少参数");
        if(request.promptVersion!=null && request.promptVersion<=0) return Result.error(400,"提示词版本不存在");
        if(request.history!=null) {
            if(request.history<1 || request.history>500) return Result.error(400,"每次补全 1–500 本");
            try { return Result.success(queue.history(request.history,request.mode,request.lang,request.direction,request.promptVersion,request.version(),request.layout())); }
            catch(IllegalArgumentException ex) { return Result.error(400,ex.getMessage()); }
        }
        if(request.gids==null || request.gids.isEmpty() || request.gids.size()>100 || request.gids.stream().anyMatch(v->v==null || v<=0))
            return Result.error(400,"请选择 1–100 个 GID");
        int count=0;
        try {
            for(long gid:new LinkedHashSet<>(request.gids))
                count+=queue.submit(gid,request.mode,request.lang,request.direction,request.retry,request.promptVersion,request.version(),request.layout());
        } catch(IllegalArgumentException ex) { return Result.error(400,ex.getMessage()); }
        return Result.success(count);
    }

    @PostMapping("/{gid}/runs/{run}/resume")
    public Result<Integer> resume(@PathVariable("gid") long gid,@PathVariable("run") String run) {
        try {
            int count=queue.resume(gid,run);
            if(count==0) return Result.error(409,"该任务已变化或无法续跑，请刷新后核对");
            return Result.success(count);
        } catch(IllegalArgumentException ex) { return Result.error(400,ex.getMessage()); }
    }

    @GetMapping("/prompts")
    public Result<?> prompts() {
        return Result.success(prompts.overview());
    }

    @PostMapping("/prompts")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> createPrompt(@RequestBody ComicPromptService.PromptRequest request) {
        try { return Result.success(prompts.create(request)); }
        catch(IllegalArgumentException ex) { return Result.error(400,ex.getMessage()); }
        catch(IllegalStateException ex) { return Result.error(409,ex.getMessage()); }
    }

    @PostMapping("/prompts/{version}/activate")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> activatePrompt(@PathVariable("version") int version) {
        try { return Result.success(prompts.activate(version)); }
        catch(IllegalArgumentException ex) { return Result.error(400,ex.getMessage()); }
        catch(IllegalStateException ex) { return Result.error(409,ex.getMessage()); }
    }

    @GetMapping("/jobs")
    public Result<?> list(@RequestParam(defaultValue="0",name="page") int page,
                          @RequestParam(defaultValue="0",name="gid") long gid) {
        return Result.success(db.queryForList("""
            SELECT c.*,g.title,g.summary_source,g.summary AS existing_summary FROM eh_comic_content c
            JOIN eh_galleries g ON g.gid=c.gid WHERE (?=0 OR c.gid=?)
            ORDER BY c.updated_at DESC,c.gid LIMIT 21 OFFSET ?
            """,gid,gid,Math.max(0,page)*20L));
    }

    private boolean analysisBusy() {
        if(benchmarks.busy()) return true;
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM eh_comic_content WHERE status IN ('STARTING','RUNNING','QUEUED'))
                """,Boolean.class));
    }

    @PostMapping("/runtime/models/upload")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> uploadModel(@RequestBody JsonNode request) {
        if(!request.isObject() || !Set.of("begin","chunk","finish","cancel").contains(request.path("op").asText())
                || !request.path("name").asText("").matches("[A-Za-z0-9][A-Za-z0-9._-]{0,85}\\.gguf")
                || !request.path("sha256").asText("").matches("[a-f0-9]{64}")
                || request.path("size").asLong()<1024 || request.path("size").asLong()>32L*1024*1024*1024
                || request.path("data").asText("").length()>4194304)
            return Result.error(400,"GGUF 文件名、大小、摘要或分片参数无效");
        if("finish".equals(request.path("op").asText()) && analysisBusy())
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

    @PostMapping("/runtime/compare")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> compare(@RequestBody ComicComparison.Request request) {
        if(analysisBusy()) return Result.error(409,"请在漫画分析队列空闲时对照评测");
        try { return Result.success(benchmarks.single(request)); }
        catch(IllegalArgumentException invalid) { return Result.error(422,invalid.getMessage()); }
        catch(RestClientException down) { return Result.error(503,"评测不可用，请检查所选模型、内存和节点状态"); }
    }

    @PostMapping("/runtime/benchmarks")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> benchmark(@RequestBody ComicBenchmarks.Plan plan) {
        try { return Result.success(benchmarks.create(plan)); }
        catch(IllegalArgumentException invalid) { return Result.error(422,invalid.getMessage()); }
        catch(RestClientException unavailable) { return Result.error(503,"无法确认节点配置"); }
    }

    @GetMapping("/runtime/benchmarks")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> benchmarks(@RequestParam(value="offset",defaultValue="0") int offset) {
        return Result.success(benchmarks.list(offset));
    }

    @GetMapping("/runtime/benchmarks/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> results(@PathVariable("id") String id) {
        try { return Result.success(benchmarks.detail(id)); }
        catch(IllegalArgumentException invalid) { return Result.error(404,invalid.getMessage()); }
    }

    @PostMapping("/runtime/benchmarks/{id}/cancel")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> cancelBatch(@PathVariable("id") String id) {
        return Result.success(benchmarks.cancel(id));
    }

    @PostMapping("/runtime/benchmarks/{id}/review/{trial}")
    @PreAuthorize("hasRole('ADMIN')")
    public Result<?> reviewTrial(@PathVariable("id") String id,@PathVariable("trial") long trial,
                                 @RequestBody ComicBenchmarks.Review review) {
        return benchmarks.review(id,trial,review)?Result.success(true):Result.error(422,"请为已完成的结果评 1 至 5 星，备注限 1000 字");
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
        if(Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM eh_comic_content WHERE status IN ('STARTING','RUNNING'))
                """,Boolean.class))) return Result.error(409,"有漫画任务正在运行，请等当前任务完成再应用");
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

    @PostMapping("/{gid}/accept")
    public Result<Void> accept(@PathVariable("gid") long gid,@RequestBody ComicMetadata.Decision choice) {
        metadata.decide(gid,choice,false);
        return Result.success();
    }

    @PostMapping("/{gid}/revoke")
    public Result<Void> revoke(@PathVariable("gid") long gid,@RequestBody ComicMetadata.Decision choice) {
        metadata.decide(gid,choice,true);
        return Result.success();
    }

    @PostMapping("/{gid}/sync/{target}")
    public Result<Integer> sync(@PathVariable("gid") long gid,@PathVariable("target") String target) {
        return Result.success(metadata.retry(gid,target));
    }

    @GetMapping("/{gid}/preview/{page}")
    public ResponseEntity<byte[]> preview(@PathVariable("gid") long gid,@PathVariable("page") int page) throws Exception {
        if(page<1 || db.queryForObject("SELECT COUNT(*) FROM eh_comic_page_cache WHERE gid=? AND page_no=?",Integer.class,gid,page)==0)
            return ResponseEntity.notFound().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_JPEG)
                .body(archive.preview(galleries.selectById(gid),page));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public Result<Void> conflict(IllegalArgumentException e) {
        return Result.error(409,e.getMessage());
    }
}
