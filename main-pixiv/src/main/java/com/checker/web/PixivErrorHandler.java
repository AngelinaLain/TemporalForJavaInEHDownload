package com.checker.web;

import com.checker.shared.Result;
import com.checker.manager.komga.PixivKomgaManager.CollectionRecoveryException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Pixiv 接口统一异常处理，将业务异常转换为错误响应。
 */
@RestControllerAdvice
public class PixivErrorHandler {
    @ExceptionHandler(CollectionRecoveryException.class)
    public Result<Void> collectionRecovery(CollectionRecoveryException exception) {
        return Result.error(503, exception.getMessage());
    }

    /**
     * 处理参数非法类异常，返回 400。
     *
     * @param exception 被捕获的异常
     * @return 错误响应
     */
    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentNotValidException.class})
    public ResponseEntity<Result<Void>> badRequest(Exception exception) {
        return ResponseEntity.badRequest().body(Result.error(400, exception.getMessage()));
    }
    /**
     * 处理状态异常，返回 503。
     *
     * @param exception 被捕获的异常
     * @return 错误响应
     */
    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Result<Void>> unavailable(IllegalStateException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Result.error(503, exception.getMessage()));
    }
}
