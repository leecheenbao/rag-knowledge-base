package com.paul.rag.resilience;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;

class CircuitBreakerAdvisorTest {

    private final CircuitBreaker breaker = ResilienceConfig.circuitBreaker("llm-test", 50, Duration.ofMinutes(1));
    private final CircuitBreakerAdvisor advisor = new CircuitBreakerAdvisor(breaker);
    private final CallAdvisorChain chain = mock(CallAdvisorChain.class);
    private final ChatClientRequest request = mock(ChatClientRequest.class);

    /**
     * 為什麼重要：Ollama 過載時繼續送請求只會讓它更難恢復，每個使用者也都要空等。
     * 連續失敗後必須立即拒絕，而且「不再呼叫」模型。
     */
    @Test
    void stopsCallingModelAfterRepeatedServiceFailures() {
        when(chain.nextCall(any())).thenThrow(new TransientAiException("503 model overloaded"));
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> advisor.adviseCall(request, chain)).isInstanceOf(TransientAiException.class);
        }

        assertThatThrownBy(() -> advisor.adviseCall(request, chain)).isInstanceOf(CallNotPermittedException.class);
        verify(chain, times(5)).nextCall(any());
    }

    /**
     * 為什麼重要：NonTransientAiException 是請求本身有問題（例如內容太長），不代表 Ollama 不健康。
     * 若計入失敗率，幾個壞請求就會把所有人擋在外面。
     */
    @Test
    void badRequestsDoNotOpenTheCircuit() {
        when(chain.nextCall(any())).thenThrow(new NonTransientAiException("400 context too long"));
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> advisor.adviseCall(request, chain)).isInstanceOf(NonTransientAiException.class);
        }

        assertThatThrownBy(() -> advisor.adviseCall(request, chain)).isInstanceOf(NonTransientAiException.class);
        verify(chain, times(11)).nextCall(any());
    }
}
