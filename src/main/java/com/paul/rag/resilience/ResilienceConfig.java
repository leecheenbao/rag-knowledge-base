package com.paul.rag.resilience;

import java.time.Duration;
import java.util.function.Predicate;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientCustomizer;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * 限流、熔斷的組裝。重試與逾時不在這裡，原因見 README「限流、熔斷、重試、逾時」：
 * 重試沿用 Spring AI 內建的（spring.ai.retry，只在單次模型呼叫內、只重試暫時性錯誤），
 * 逾時設在 HTTP 用戶端（spring.http.clients.read-timeout），兩者都不再用 Resilience4j 包一層，避免重複。
 */
@Configuration
public class ResilienceConfig {

    private static final Logger log = LoggerFactory.getLogger(ResilienceConfig.class);

    /**
     * 只有「服務端」問題才計入失敗率。NonTransientAiException 是請求本身有問題（例如模型名稱錯、內容太長），
     * 換一個請求就會成功，不代表 Ollama 不健康，不能因此把所有人擋掉。
     */
    static final Predicate<Throwable> SERVICE_FAILURE = e -> {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof NonTransientAiException) {
                return false;
            }
        }
        return true;
    };

    @Bean
    CircuitBreaker llmCircuitBreaker(@Value("${rag.resilience.llm.failure-rate}") float failureRate,
                                     @Value("${rag.resilience.llm.open-duration}") Duration openDuration) {
        return circuitBreaker("llm", failureRate, openDuration);
    }

    @Bean
    CircuitBreaker rerankCircuitBreaker(@Value("${rag.resilience.rerank.failure-rate}") float failureRate,
                                        @Value("${rag.resilience.rerank.open-duration}") Duration openDuration) {
        return circuitBreaker("rerank", failureRate, openDuration);
    }

    /** 套用到所有由 ChatClient.Builder 建立的用戶端：問答、追問改寫、工具助理。 */
    @Bean
    ChatClientCustomizer circuitBreakerCustomizer(CircuitBreaker llmCircuitBreaker) {
        return builder -> builder.defaultAdvisors(new CircuitBreakerAdvisor(llmCircuitBreaker));
    }

    @Bean
    FilterRegistrationBean<RateLimitFilter> rateLimitFilter(@Value("${rag.resilience.rate-limit.limit}") int limit,
                                                            @Value("${rag.resilience.rate-limit.period}") Duration period) {
        FilterRegistrationBean<RateLimitFilter> registration =
                new FilterRegistrationBean<>(new RateLimitFilter(limit, period));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);   // 在 TraceIdFilter 之後，429 也帶追蹤 ID
        return registration;
    }

    static CircuitBreaker circuitBreaker(String name, float failureRate, Duration openDuration) {
        CircuitBreaker breaker = CircuitBreaker.of(name, CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)                // 樣本太少不判斷，避免一兩次失敗就斷開
                .failureRateThreshold(failureRate)
                .waitDurationInOpenState(openDuration)
                .permittedNumberOfCallsInHalfOpenState(2)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordException(SERVICE_FAILURE)
                .build());
        breaker.getEventPublisher().onStateTransition(e ->
                log.warn("熔斷器 {} 狀態：{}", name, e.getStateTransition()));
        return breaker;
    }
}
