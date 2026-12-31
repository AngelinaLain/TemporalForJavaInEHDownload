package com.checker.web.ai;

import com.checker.service.content.ComicQueue;
import com.checker.service.content.ComicTaskQueries;
import com.checker.shared.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashSet;
import java.util.List;

/** 提交、恢复及分页查询漫画任务。 */
@RestController
@RequestMapping("/api/comic-content")
@RequiredArgsConstructor
public class ComicJobController extends ComicController {
    private final ComicQueue queue;
    private final ComicTaskQueries tasks;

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

    @GetMapping("/jobs")
    public Result<?> list(@RequestParam(defaultValue="0",name="page") int page,
                          @RequestParam(defaultValue="0",name="gid") long gid) {
        return Result.success(tasks.list(page, gid));
    }
}
