package com.paul.rag.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.paul.rag.chat.ChatService;
import com.paul.rag.retrieval.RelativeScoreVectorStore;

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
                          @Value("${rag.retrieval.max-gap-from-top}") double maxGapFromTop) {
        return builder
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(
                        QuestionAnswerAdvisor.builder(new RelativeScoreVectorStore(vectorStore, maxGapFromTop))
                                .searchRequest(SearchRequest.builder()
                                        .topK(topK)
                                        .similarityThreshold(threshold)
                                        .build())
                                .build())
                .build();
    }
}
