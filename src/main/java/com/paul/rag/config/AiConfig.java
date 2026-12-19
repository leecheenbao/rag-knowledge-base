package com.paul.rag.config;

import java.time.Duration;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.paul.rag.chat.ChatService;
import com.paul.rag.retrieval.HttpReranker;
import com.paul.rag.retrieval.RelativeScoreVectorStore;
import com.paul.rag.retrieval.RerankingVectorStore;

@Configuration
public class AiConfig {

    private static final String SYSTEM_PROMPT = """
            你是企業知識庫助理。只根據提供的參考資料回答；
            資料中找不到答案時，只回答「%s」，不要自行編造。
            回答使用繁體中文。
            """.formatted(ChatService.NO_ANSWER);

    /**
     * 每次提問都會由 QuestionAnswerAdvisor 先到向量庫檢索相關片段，再塞進 prompt（RAG）。
     * 多輪對話記憶由 ChatService 在呼叫成功後才寫入，見該類別說明。
     */
    @Bean
    ChatClient chatClient(ChatClient.Builder builder,
                          VectorStore vectorStore,
                          @Value("${rag.retrieval.top-k}") int topK,
                          @Value("${rag.retrieval.similarity-threshold}") double threshold,
                          @Value("${rag.retrieval.max-gap-from-top}") double maxGapFromTop,
                          @Value("${rag.rerank.enabled}") boolean rerankEnabled,
                          @Value("${rag.rerank.base-url}") String rerankUrl,
                          @Value("${rag.rerank.candidates}") int candidates,
                          @Value("${rag.rerank.min-score}") double minRerankScore,
                          @Value("${rag.rerank.timeout}") Duration rerankTimeout) {
        // 不啟用 rerank、或 rerank 服務無法使用時：向量分數＋相對門檻
        VectorStore retrieval = new RelativeScoreVectorStore(vectorStore, maxGapFromTop);
        if (rerankEnabled) {
            retrieval = new RerankingVectorStore(vectorStore, new HttpReranker(rerankUrl, rerankTimeout),
                    candidates, minRerankScore, retrieval);
        }
        return builder
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(
                        QuestionAnswerAdvisor.builder(retrieval)
                                .searchRequest(SearchRequest.builder()
                                        .topK(topK)
                                        .similarityThreshold(threshold)
                                        .build())
                                .build())
                .build();
    }
}
