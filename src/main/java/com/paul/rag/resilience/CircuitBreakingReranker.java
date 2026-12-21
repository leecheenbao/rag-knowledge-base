package com.paul.rag.resilience;

import java.util.List;

import com.paul.rag.retrieval.Reranker;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;

/**
 * rerank 服務的熔斷器。rerank 掛掉時本來就會降級為向量分數（RerankingVectorStore），
 * 但每個請求都要先等 HTTP 逾時（10 秒）才降級；斷開後直接降級，不必每次空等。
 */
public class CircuitBreakingReranker implements Reranker {

    private final Reranker delegate;
    private final CircuitBreaker circuitBreaker;

    public CircuitBreakingReranker(Reranker delegate, CircuitBreaker circuitBreaker) {
        this.delegate = delegate;
        this.circuitBreaker = circuitBreaker;
    }

    @Override
    public List<Rank> rerank(String query, List<String> texts) {
        return circuitBreaker.executeSupplier(() -> delegate.rerank(query, texts));
    }
}
