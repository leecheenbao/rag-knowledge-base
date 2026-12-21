package com.paul.rag.chat;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.ResourceAccessException;

/** 把 AI 服務的錯誤轉成清楚的錯誤碼與訊息，而不是一律 500。 */
@RestControllerAdvice
public class ApiErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiErrorHandler.class);

    public record ApiError(String code, String message) {}

    @ExceptionHandler({NonTransientAiException.class, TransientAiException.class, ResourceAccessException.class})
    public ResponseEntity<ApiError> handleAiError(Exception e) {
        ApiError error = describe(e);
        log.warn("AI 服務呼叫失敗：{}", e.getMessage());
        HttpStatus status = e instanceof NonTransientAiException ? HttpStatus.BAD_GATEWAY : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status).body(error);
    }

    /** 熔斷中：不打模型、立即失敗，讓 Ollama 有時間恢復。 */
    @ExceptionHandler(CallNotPermittedException.class)
    public ResponseEntity<ApiError> handleCircuitOpen(CallNotPermittedException e) {
        log.warn("熔斷中，拒絕請求：{}", e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(describe(e));
    }

    /** 串流錯誤會被 Spring AI 包成 IllegalStateException，所以往 cause 找出真正的 AI 例外。 */
    static ApiError describe(Throwable error) {
        Throwable e = rootAiCause(error);
        if (e instanceof CallNotPermittedException) {
            return new ApiError("AI_CIRCUIT_OPEN", "AI 服務近期失敗率過高，暫停接受請求，請稍後再試");
        }
        if (e instanceof NonTransientAiException) {
            return new ApiError("AI_MODEL_ERROR", "AI 模型呼叫失敗（請確認模型已下載且名稱正確）：" + e.getMessage());
        }
        if (e instanceof TransientAiException || e instanceof ResourceAccessException) {
            return new ApiError("AI_SERVICE_UNAVAILABLE", "AI 服務暫時無法連線，請稍後再試：" + e.getMessage());
        }
        return new ApiError("INTERNAL_ERROR", "系統錯誤：" + e.getMessage());
    }

    private static Throwable rootAiCause(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof NonTransientAiException || e instanceof TransientAiException
                    || e instanceof ResourceAccessException || e instanceof CallNotPermittedException) {
                return e;
            }
        }
        return error;
    }
}
