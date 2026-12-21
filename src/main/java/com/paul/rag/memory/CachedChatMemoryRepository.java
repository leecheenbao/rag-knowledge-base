package com.paul.rag.memory;

import java.util.List;

import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.Message;

/**
 * 在 MySQL（JdbcChatMemoryRepository）外包一層 Redis 快取。
 *
 * <ul>
 *   <li>MySQL 是唯一資料來源；Redis 只是快取，清空也不會遺失對話。</li>
 *   <li>讀：先查 Redis，沒有才查 MySQL 並回填。每次提問都要讀整段歷史，進行中的對話因此不必每次查資料庫。</li>
 *   <li>寫：先寫 MySQL，成功後再更新 Redis（write-through），下一輪讀到的就是最新內容。</li>
 * </ul>
 */
public class CachedChatMemoryRepository implements ChatMemoryRepository {

    private final ChatMemoryRepository delegate;
    private final ChatMemoryCache cache;

    public CachedChatMemoryRepository(ChatMemoryRepository delegate, ChatMemoryCache cache) {
        this.delegate = delegate;
        this.cache = cache;
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        return cache.get(conversationId).orElseGet(() -> {
            List<Message> messages = delegate.findByConversationId(conversationId);
            cache.put(conversationId, messages);
            return messages;
        });
    }

    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        delegate.saveAll(conversationId, messages);
        cache.put(conversationId, messages);
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        delegate.deleteByConversationId(conversationId);
        cache.evict(List.of(conversationId));
    }

    @Override
    public List<String> findConversationIds() {
        return delegate.findConversationIds();
    }
}
