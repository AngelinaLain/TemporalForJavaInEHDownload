package com.checker.web.ai;

import com.checker.service.content.ComicPromptService;
import com.checker.shared.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** 管理漫画提示词及启用版本。 */
@RestController
@RequestMapping("/api/comic-content")
@RequiredArgsConstructor
public class ComicPromptController extends ComicController {
    private final ComicPromptService prompts;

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
}
