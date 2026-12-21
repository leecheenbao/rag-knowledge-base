package com.paul.rag.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.core.Ordered;
import reactor.core.publisher.Flux;

/**
 * 模型服務的熔斷器，以 advisor 掛在所有 ChatClient 上（問答、追問改寫、工具助理），
 * 並排在最外層，所以檢索時的 embedding 呼叫失敗也會計入。
 *
 * <p>Ollama 過載或當機時，每個請求都要等到逾時或重試用完才失敗，執行緒一路堆積。
 * 失敗率超過門檻就「斷開」一段時間：期間請求直接回 503，不再打 Ollama，讓它有機會恢復；
 * 之後放少量請求試探，成功才恢復正常。
 */
public class CircuitBreakerAdvisor implements CallAdvisor, StreamAdvisor {

    private final CircuitBreaker circuitBreaker;

    public CircuitBreakerAdvisor(CircuitBreaker circuitBreaker) {
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        return circuitBreaker.executeSupplier(() -> chain.nextCall(request));
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return chain.nextStream(request).transformDeferred(CircuitBreakerOperator.of(circuitBreaker));
    }

    @Override
    public String getName() {
        return "CircuitBreakerAdvisor";
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
