package com.paul.rag.tools;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

import com.paul.rag.ingest.DocumentRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ToolsConfig {

    @Bean
    AssistantTools assistantTools(DocumentRepository documents,
                                  @Value("${rag.rerank.base-url}") String rerankUrl,
                                  @Value("${spring.ai.ollama.base-url}") String ollamaUrl) {
        Map<String, String> health = new LinkedHashMap<>();
        health.put("rerank 服務", rerankUrl + "/health");
        health.put("Ollama 模型服務", ollamaUrl + "/api/version");
        return new AssistantTools(documents, Clock.system(ZoneId.of("Asia/Taipei")), health, Duration.ofSeconds(2));
    }
}
