package com.paul.rag.retrieval;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 呼叫 TEI（HuggingFace Text Embeddings Inference）相容的 /rerank API。
 * 本機由 reranker/app.py 提供；換成 TEI 或其他相容服務只需改 base-url。
 */
public class HttpReranker implements Reranker {

    private final RestClient client;

    public HttpReranker(String baseUrl, Duration timeout) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    private record Request(String query, List<String> texts) {}

    @Override
    public List<Rank> rerank(String query, List<String> texts) {
        return client.post()
                .uri("/rerank")
                .body(new Request(query, texts))
                .retrieve()
                .body(new ParameterizedTypeReference<List<Rank>>() {});
    }
}
