package com.paul.rag.resilience;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import com.paul.rag.retrieval.Reranker;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class CircuitBreakingRerankerTest {

    /**
     * 為什麼重要：rerank 掛掉時每次都要等 10 秒逾時才降級。斷開後要立即丟出 RuntimeException、
     * 不呼叫 HTTP，RerankingVectorStore 才會馬上改用向量分數。
     */
    @Test
    void failsFastWithoutCallingServiceOnceOpen() {
        Reranker http = mock(Reranker.class);
        when(http.rerank(any(), anyList())).thenThrow(new ResourceAccessException("Read timed out"));
        Reranker reranker = new CircuitBreakingReranker(http,
                ResilienceConfig.circuitBreaker("rerank-test", 50, Duration.ofMinutes(1)));
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> reranker.rerank("q", List.of("a"))).isInstanceOf(ResourceAccessException.class);
        }

        assertThatThrownBy(() -> reranker.rerank("q", List.of("a")))
                .isInstanceOf(CallNotPermittedException.class)
                .isInstanceOf(RuntimeException.class);   // RerankingVectorStore 以 catch RuntimeException 降級
        verify(http, times(5)).rerank(any(), anyList());
    }
}
