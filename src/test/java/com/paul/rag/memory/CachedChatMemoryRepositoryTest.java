package com.paul.rag.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

class CachedChatMemoryRepositoryTest {

    private final ChatMemoryRepository mysql = mock(ChatMemoryRepository.class);
    private final ChatMemoryCache cache = mock(ChatMemoryCache.class);
    private final CachedChatMemoryRepository repository = new CachedChatMemoryRepository(mysql, cache);

    private final List<Message> conversation = List.of(new UserMessage("特休要提前幾天？"), new AssistantMessage("三個工作天。"));

    /** 為什麼重要：每次提問都要讀整段歷史，進行中的對話命中快取時不該再查 MySQL，這是加快取的目的。 */
    @Test
    void cacheHitDoesNotQueryMysql() {
        when(cache.get("c1")).thenReturn(Optional.of(conversation));

        assertThat(repository.findByConversationId("c1")).isEqualTo(conversation);
        verify(mysql, never()).findByConversationId(any());
    }

    /**
     * 為什麼重要：Redis 過期、被清空或掛掉時（get 皆回 empty），對話必須還在，
     * 因為 MySQL 才是資料來源；讀到之後回填，下一輪就能命中。
     */
    @Test
    void cacheMissReadsMysqlAndFillsCache() {
        when(cache.get("c1")).thenReturn(Optional.empty());
        when(mysql.findByConversationId("c1")).thenReturn(conversation);

        assertThat(repository.findByConversationId("c1")).isEqualTo(conversation);
        verify(cache).put("c1", conversation);
    }

    /** 為什麼重要：先寫快取再寫 MySQL 的話，MySQL 失敗時快取會有資料庫不存在的對話。 */
    @Test
    void savesToMysqlBeforeCache() {
        repository.saveAll("c1", conversation);

        InOrder order = inOrder(mysql, cache);
        order.verify(mysql).saveAll("c1", conversation);
        order.verify(cache).put("c1", conversation);
    }

    /** 為什麼重要：同上，MySQL 寫入失敗時快取不能先「看起來成功」。 */
    @Test
    void mysqlFailureLeavesCacheUntouched() {
        doThrow(new IllegalStateException("MySQL down")).when(mysql).saveAll(any(), anyList());

        assertThatThrownBy(() -> repository.saveAll("c1", conversation)).isInstanceOf(IllegalStateException.class);
        verify(cache, never()).put(any(), anyList());
    }
}
