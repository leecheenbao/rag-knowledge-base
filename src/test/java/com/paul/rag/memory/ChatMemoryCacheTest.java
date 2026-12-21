package com.paul.rag.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

class ChatMemoryCacheTest {

    @SuppressWarnings("unchecked")
    private final ListOperations<String, String> lists = mock(ListOperations.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ChatMemoryCache cache = new ChatMemoryCache(redis, Duration.ofMinutes(30));

    ChatMemoryCacheTest() {
        when(redis.opsForList()).thenReturn(lists);
    }

    /** 為什麼重要：模型的回答常有換行、Tab（表格、清單），存進快取再讀出必須一字不差。 */
    @Test
    void messagesSurviveRoundTripIncludingTabsAndNewlines() {
        String answer = "學歷：\n1.\t資策會\n2.\t海洋大學";
        Message decoded = ChatMemoryCache.decode(ChatMemoryCache.encode(new AssistantMessage(answer)));

        assertThat(decoded.getMessageType()).isEqualTo(MessageType.ASSISTANT);
        assertThat(decoded.getText()).isEqualTo(answer);
    }

    /** 為什麼重要：TTL 要從「最後一次使用」起算，進行中的對話不該因為開始得早就被移出快取。 */
    @Test
    void cacheHitRefreshesTtl() {
        when(lists.range("rag:memory:c1", 0, -1)).thenReturn(List.of("USER\t特休要提前幾天？"));

        assertThat(cache.get("c1")).hasValueSatisfying(m -> assertThat(m).hasSize(1));
        verify(redis).expire("rag:memory:c1", Duration.ofMinutes(30));
    }

    /** 為什麼重要：Redis 只是快取，它掛掉時要當成沒命中，讓呼叫端改讀 MySQL，而不是讓問答失敗。 */
    @Test
    void redisDownIsTreatedAsCacheMiss() {
        when(lists.range(anyString(), anyLong(), anyLong()))
                .thenThrow(new RedisConnectionFailureException("Connection refused"));

        assertThat(cache.get("c1")).isEmpty();
    }

    /**
     * 為什麼重要（實測發生過的資料遺失）：Redis 短暫失聯時這一輪只寫進 MySQL，快取還是舊的。
     * 恢復後若讀到舊快取，下一輪會用舊歷史整段覆蓋 MySQL，把失聯期間的對話刪掉。
     */
    @Test
    void failedCacheWriteBypassesStaleCacheUntilNextSuccessfulWrite() {
        when(redis.delete(anyString())).thenThrow(new RedisConnectionFailureException("timeout"));
        cache.put("c1", List.of(new UserMessage("Q3"), new AssistantMessage("A3")));

        when(lists.range("rag:memory:c1", 0, -1)).thenReturn(List.of("USER\tQ1", "ASSISTANT\tA1"));
        assertThat(cache.get("c1")).as("Redis 恢復後也不能讀舊快取").isEmpty();

        org.mockito.Mockito.reset(redis);
        when(redis.opsForList()).thenReturn(lists);
        cache.put("c1", List.of(new UserMessage("Q3"), new AssistantMessage("A3")));
        assertThat(cache.get("c1")).as("快取重新寫入成功後恢復使用").isPresent();
    }

    /** 為什麼重要：寫入快取失敗不能讓已經寫進 MySQL 的那一輪問答回報失敗。 */
    @Test
    void redisDownOnPutDoesNotThrow() {
        when(redis.delete(anyString())).thenThrow(new RedisConnectionFailureException("Connection refused"));

        cache.put("c1", List.of(new UserMessage("Q"), new AssistantMessage("A")));
    }
}
