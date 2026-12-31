package com.checker.web.ai;

import com.checker.service.content.ComicMetadata;
import com.checker.service.content.ComicProfiles;
import com.checker.shared.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 管理漫画元数据、向量、采纳与同步。 */
@RestController
@RequestMapping("/api/comic-content")
@RequiredArgsConstructor
public class ComicMetadataController extends ComicController {
    private final ComicProfiles profiles;
    private final ComicMetadata metadata;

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
}
