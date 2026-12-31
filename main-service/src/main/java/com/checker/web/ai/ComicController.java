package com.checker.web.ai;

import com.checker.shared.Result;
import org.springframework.web.bind.annotation.ExceptionHandler;

/** 漫画接口共享的参数冲突响应，只应用于本组控制器。 */
public abstract class ComicController {
    @ExceptionHandler(IllegalArgumentException.class)
    public Result<Void> conflict(IllegalArgumentException e) {
        return Result.error(409,e.getMessage());
    }
}
