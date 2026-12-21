package com.paul.rag.ingest;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.RowMapper;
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

    public void update(String id, String fileName, String contentType, long sizeBytes, int chunkCount) {
        jdbc.sql("""
                        UPDATE knowledge_document
                        SET file_name = :fileName, content_type = :contentType, size_bytes = :sizeBytes, chunk_count = :chunkCount
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("fileName", fileName)
                .param("contentType", contentType)
                .param("sizeBytes", sizeBytes)
                .param("chunkCount", chunkCount)
                .update();
    }

    public void delete(String id) {
        jdbc.sql("DELETE FROM knowledge_document WHERE id = :id").param("id", id).update();
    }

    public Optional<KnowledgeDocument> findById(String id) {
        return jdbc.sql(SELECT + " WHERE id = :id").param("id", id).query(ROW).optional();
    }

    public Optional<KnowledgeDocument> findByFileName(String fileName) {
        return jdbc.sql(SELECT + " WHERE file_name = :fileName LIMIT 1").param("fileName", fileName).query(ROW).optional();
    }

    public List<KnowledgeDocument> findAll() {
        return jdbc.sql(SELECT + " ORDER BY created_at DESC").query(ROW).list();
    }

    private static final String SELECT =
            "SELECT id, file_name, content_type, size_bytes, chunk_count, created_at FROM knowledge_document";

    private static final RowMapper<KnowledgeDocument> ROW = (rs, i) -> new KnowledgeDocument(
            rs.getString("id"),
            rs.getString("file_name"),
            rs.getString("content_type"),
            rs.getLong("size_bytes"),
            rs.getInt("chunk_count"),
            rs.getTimestamp("created_at").toLocalDateTime());
}
