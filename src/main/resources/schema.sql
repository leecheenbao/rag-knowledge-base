CREATE TABLE IF NOT EXISTS knowledge_document (
    id           CHAR(36)     NOT NULL PRIMARY KEY,
    file_name    VARCHAR(255) NOT NULL,
    content_type VARCHAR(100),
    size_bytes   BIGINT       NOT NULL,
    chunk_count  INT          NOT NULL,
    created_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_knowledge_document_created_at (created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
