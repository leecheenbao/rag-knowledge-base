package com.paul.rag.ingest;

import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class SplitterConfig {

    @Bean
    TokenTextSplitter tokenTextSplitter(@Value("${rag.chunk.size}") int chunkSize) {
        return TokenTextSplitter.builder()
                .withChunkSize(chunkSize)
                .build();
    }
}
