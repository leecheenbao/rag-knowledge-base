package com.paul.rag.ingest;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DocumentRepository {

    private final JdbcClient jdbc;

    public DocumentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void save(String id, String fileName, String contentType, long sizeBytes, int chunkCount) {
        jdbc.sql("""
                        INSERT INTO knowledge_document (id, file_name, content_type, size_bytes, chunk_count)
                        VALUES (:id, :fileName, :contentType, :sizeBytes, :chunkCount)
                        """)
                .param("id", id)
                .param("fileName", fileName)
                .param("contentType", contentType)
                .param("sizeBytes", sizeBytes)
                .param("chunkCount", chunkCount)
                .update();
    }

    public List<KnowledgeDocument> findAll() {
        return jdbc.sql("""
                        SELECT id, file_name, content_type, size_bytes, chunk_count, created_at
                        FROM knowledge_document
                        ORDER BY created_at DESC
                        """)
                .query((rs, i) -> new KnowledgeDocument(
                        rs.getString("id"),
                        rs.getString("file_name"),
                        rs.getString("content_type"),
                        rs.getLong("size_bytes"),
                        rs.getInt("chunk_count"),
                        rs.getTimestamp("created_at").toLocalDateTime()))
                .list();
    }
}
