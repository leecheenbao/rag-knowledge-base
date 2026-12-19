package com.paul.rag.ingest;

import java.time.LocalDateTime;

/** 存在 MySQL 的文件紀錄；向量片段的 metadata 以 documentId 對應回這筆紀錄。 */
public record KnowledgeDocument(
        String id,
        String fileName,
        String contentType,
        long sizeBytes,
        int chunkCount,
        LocalDateTime createdAt) {
}
