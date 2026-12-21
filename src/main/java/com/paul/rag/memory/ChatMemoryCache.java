package com.paul.rag.memory;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 對話記憶在 Redis 中的快取。每段對話一個 list，每次讀寫都重設 TTL，閒置超過 TTL 自動移除。
 * Redis 無法使用時只記錄警告，呼叫端改讀寫 MySQL。
 *
 * <p><b>不能讀到過期的快取</b>：對話記憶寫入時會用「讀到的歷史 + 新的一輪」整段覆蓋 MySQL，
 * 讀到舊快取就等於刪掉 MySQL 裡較新的訊息。所以某段對話的快取更新失敗後，記在 stale 中，
 * 之後一律略過快取直接讀 MySQL，直到下一次成功寫入快取為止（Redis 本身也設定為不保存資料，重啟後必為空）。
 * stale 只存在本機記憶體，多台應用程式共用 Redis 時需改用其他機制（例如寫入版本號）。
 *
 * <p>每則訊息存成「類型 + Tab + 內容」。類型不含 Tab，只切第一個 Tab，內容可含任何字元。
 */
public class ChatMemoryCache {

    private static final Logger log = LoggerFactory.getLogger(ChatMemoryCache.class);
    static final String KEY_PREFIX = "rag:memory:";

    private final StringRedisTemplate redis;
    private final Duration ttl;
    private final Set<String> stale = ConcurrentHashMap.newKeySet();

    public ChatMemoryCache(StringRedisTemplate redis, Duration ttl) {
        this.redis = redis;
        this.ttl = ttl;
    }

    /** @return 快取中的對話；沒有快取或 Redis 無法使用時為 empty */
    public Optional<List<Message>> get(String conversationId) {
        if (stale.contains(conversationId)) {
            return Optional.empty();
        }
        String key = KEY_PREFIX + conversationId;
        try {
            List<String> cached = redis.opsForList().range(key, 0, -1);
            if (cached == null || cached.isEmpty()) {
                return Optional.empty();
            }
            redis.expire(key, ttl);
            return Optional.of(cached.stream().map(ChatMemoryCache::decode).toList());
        } catch (RuntimeException e) {
            log.warn("Redis 無法使用，改讀 MySQL：{}", e.getMessage());
            return Optional.empty();
        }
    }

    public void put(String conversationId, List<Message> messages) {
        if (messages.isEmpty()) {
            return;
        }
        String key = KEY_PREFIX + conversationId;
        try {
            redis.delete(key);
            redis.opsForList().rightPushAll(key, messages.stream().map(ChatMemoryCache::encode).toList());
            redis.expire(key, ttl);
            stale.remove(conversationId);
        } catch (RuntimeException e) {
            stale.add(conversationId);
            log.warn("Redis 無法使用，未更新快取，此對話改讀 MySQL 直到快取更新成功：{}", e.getMessage());
        }
    }

    public void evict(List<String> conversationIds) {
        try {
            redis.delete(conversationIds.stream().map(id -> KEY_PREFIX + id).toList());
        } catch (RuntimeException e) {
            stale.addAll(conversationIds);
            log.warn("Redis 無法使用，未清除快取，這些對話改讀 MySQL：{}", e.getMessage());
        }
    }

    static String encode(Message m) {
        return m.getMessageType().name() + "\t" + m.getText();
    }

    static Message decode(String entry) {
        int tab = entry.indexOf('\t');
        String text = entry.substring(tab + 1);
        return switch (MessageType.valueOf(entry.substring(0, tab))) {
            case USER -> new UserMessage(text);
            case ASSISTANT -> new AssistantMessage(text);
            case SYSTEM -> new SystemMessage(text);
            default -> throw new IllegalStateException("不支援的訊息類型：" + entry.substring(0, tab));
        };
    }
}
