package com.paul.rag.memory;

import java.time.Duration;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 自行建立 ChatMemory，在 Spring AI 自動設定的 JDBC repository 外包一層 Redis 快取。
 * 快取不註冊成 ChatMemoryRepository bean，否則會讓自動設定的 JDBC repository（與建表）失效。
 */
@Configuration
@EnableScheduling
public class ChatMemoryConfig {

    @Bean
    ChatMemoryCache chatMemoryCache(StringRedisTemplate redis, @Value("${rag.memory.cache-ttl}") Duration ttl) {
        return new ChatMemoryCache(redis, ttl);
    }

    @Bean
    ChatMemory chatMemory(ChatMemoryRepository jdbcRepository, ChatMemoryCache cache) {
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(new CachedChatMemoryRepository(jdbcRepository, cache))
                .build();
    }
}
