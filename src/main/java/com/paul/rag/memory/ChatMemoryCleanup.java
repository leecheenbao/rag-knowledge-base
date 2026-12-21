package com.paul.rag.memory;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定期刪除 MySQL 中太久沒有活動的對話。每則訊息有自己的時間，取對話中最新一則作為最後活動時間，
 * 所以只要對話還在進行，就不會被刪除。
 */
@Component
public class ChatMemoryCleanup {

    private static final Logger log = LoggerFactory.getLogger(ChatMemoryCleanup.class);

    private final JdbcClient jdbc;
    private final ChatMemoryCache cache;
    private final Duration retention;

    public ChatMemoryCleanup(JdbcClient jdbc, ChatMemoryCache cache,
                             @Value("${rag.memory.retention}") Duration retention) {
        this.jdbc = jdbc;
        this.cache = cache;
        this.retention = retention;
    }

    @Scheduled(cron = "${rag.memory.cleanup-cron}")
    public void scheduledCleanup() {
        purgeInactiveSince(Instant.now().minus(retention));
    }

    /** @return 刪除的對話數 */
    public int purgeInactiveSince(Instant cutoff) {
        List<String> stale = jdbc.sql("""
                        select conversation_id from SPRING_AI_CHAT_MEMORY
                        group by conversation_id having max(timestamp) < :cutoff
                        """)
                .param("cutoff", Timestamp.from(cutoff))
                .query(String.class)
                .list();
        if (stale.isEmpty()) {
            return 0;
        }
        int rows = jdbc.sql("delete from SPRING_AI_CHAT_MEMORY where conversation_id in (:ids)")
                .param("ids", stale)
                .update();
        cache.evict(stale);
        log.info("清理 {} 段閒置超過 {} 天的對話（{} 則訊息）", stale.size(), retention.toDays(), rows);
        return stale.size();
    }
}
