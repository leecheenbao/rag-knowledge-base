package com.paul.rag.config;

import java.time.Duration;
import java.util.function.Function;
import java.util.function.Predicate;

import javax.sql.DataSource;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.paul.rag.chat.ChatService;
import com.paul.rag.resilience.CircuitBreakingReranker;
import com.paul.rag.retrieval.HttpReranker;
import com.paul.rag.retrieval.HybridVectorStore;
import com.paul.rag.retrieval.KeywordSearch;
import com.paul.rag.retrieval.RelativeScoreVectorStore;
import com.paul.rag.retrieval.Reranker;
import com.paul.rag.retrieval.RerankingVectorStore;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;

@Configuration
public class AiConfig {

    private static final String SYSTEM_PROMPT = """
            你是企業知識庫助理。只根據提供的參考資料回答；
            資料中找不到答案時，只回答「%s」，不要自行編造。
            回答使用繁體中文。
            """.formatted(ChatService.NO_ANSWER);

    /**
     * 取代 QuestionAnswerAdvisor 內建的英文範本。內建範本下，資料「講到相關主題、卻沒回答這個問題」時，
     * 7B 模型會用常識或其他章節的規定補一個看似合理的答案（eval/grounding_eval.py 中 5 題只拒答 1 題）。
     *
     * <p>幾個關鍵（以同一組題目比較多個版本得出）：
     * 規則放在資料前、問題放最後，模型較會遵守；只叫它「找不到就拒答」容易過度拒答，
     * 要先叫它找出相關句子，並說明答案不必和問題用字相同；「每條規定只適用於所在章節」
     * 防止把特休的「直屬主管核准」套到遠端工作上。
     */
    private static final String QA_TEMPLATE = """
            回答規則：
            1. 先從參考資料中找出與問題相關的句子，答案不必和問題用字相同。
            2. 只能依照這些句子明確寫出的內容回答，不可用常識推測。
            3. 每條規定只適用於它所在的章節，不可套用到其他章節的事項。
            4. 參考資料沒有寫出問題的答案時，只回答「%s」。
            5. 使用繁體中文，直接回答。

            參考資料：
            ---------------------
            {question_answer_context}
            ---------------------

            問題：{query}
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
                          @Value("${rag.rerank.timeout}") Duration rerankTimeout,
                          @Value("${rag.hybrid.enabled}") boolean hybridEnabled,
                          @Value("${rag.hybrid.rare-term-min-idf}") double rareTermMinIdf,
                          @Qualifier("vectorDataSource") DataSource vectorDataSource,
                          CircuitBreaker rerankCircuitBreaker) {
        // 不啟用 rerank、或 rerank 服務無法使用時：向量分數＋相對門檻
        VectorStore retrieval = new RelativeScoreVectorStore(vectorStore, maxGapFromTop);
        if (rerankEnabled) {
            // 候選來源：混合檢索（向量＋關鍵字，RRF 合併）或只用向量
            VectorStore candidateSource = vectorStore;
            Function<String, Predicate<Document>> alwaysKeep = query -> doc -> false;
            if (hybridEnabled) {
                KeywordSearch keywordSearch = new KeywordSearch(vectorDataSource, rareTermMinIdf);
                candidateSource = new HybridVectorStore(vectorStore, keywordSearch);
                alwaysKeep = keywordSearch::exactRareTermMatch;
            }
            Reranker reranker = new CircuitBreakingReranker(new HttpReranker(rerankUrl, rerankTimeout), rerankCircuitBreaker);
            retrieval = new RerankingVectorStore(candidateSource, reranker,
                    candidates, minRerankScore, retrieval, alwaysKeep);
        }
        return builder
                .defaultSystem(SYSTEM_PROMPT)
                .defaultAdvisors(
                        QuestionAnswerAdvisor.builder(retrieval)
                                .promptTemplate(new PromptTemplate(QA_TEMPLATE))
                                .searchRequest(SearchRequest.builder()
                                        .topK(topK)
                                        .similarityThreshold(threshold)
                                        .build())
                                .build())
                .build();
    }
}
