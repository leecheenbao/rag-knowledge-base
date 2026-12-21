package com.paul.rag.ingest;

import java.util.List;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 查詢某份文件在 pgvector 中有哪些片段。VectorStore 介面只能用相似度查詢，
 * 無法「列出某份文件的全部片段」，所以直接查 vector_store 表。
 */
@Component
public class ChunkIndex {

    private final JdbcTemplate jdbc;

    public ChunkIndex(@Qualifier("vectorDataSource") DataSource vectorDataSource) {
        this.jdbc = new JdbcTemplate(vectorDataSource);
    }

    public List<String> chunkIdsOf(String documentId) {
        return jdbc.queryForList(
                "select id::text from vector_store where metadata->>'" + DocumentIngestionService.DOCUMENT_ID_KEY + "' = ?",
                String.class, documentId);
    }
}
