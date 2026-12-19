package com.paul.rag.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.rag.preretrieval.query.transformation.CompressionQueryTransformer;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 追問改寫（query rewriting）：把「那如果是瑕疵品呢？」這類依賴上下文的追問，
 * 結合對話歷史改寫成「瑕疵品退貨的運費由誰負擔？」這種獨立完整的問題，再拿去檢索。
 * 否則檢索只看到短短一句追問，抓不到主題，會撈進不相關的文件。
 */
@Configuration
public class QueryRewriteConfig {

    /** Spring AI 預設提示詞是英文，模型容易把問題改寫成英文；這裡改用繁體中文版本。 */
    private static final String PROMPT = """
            你是查詢改寫助手。請根據對話歷史，把使用者的追問改寫成一個完整、獨立、
            不需要上下文也看得懂的問題，用於知識庫檢索。
            規則：
            1. 保留使用者原本的意圖，不要加入歷史中沒有的資訊。
            2. 把「那」「他」「這個」等指代詞，換成對話歷史中對應的具體名詞。
            3. 只輸出改寫後的問題，不要回答、不要解釋。
            4. 使用繁體中文。

            對話歷史：
            {history}

            追問：
            {query}

            改寫後的問題：
            """;

    @Bean
    QueryTransformer followUpQueryTransformer(ChatClient.Builder builder) {
        return CompressionQueryTransformer.builder()
                // 改寫要穩定、可重現，溫度設 0
                .chatClientBuilder(builder.defaultOptions(ChatOptions.builder().temperature(0.0)))
                .promptTemplate(new PromptTemplate(PROMPT))
                .build();
    }
}
