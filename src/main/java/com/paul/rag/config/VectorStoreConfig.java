package com.paul.rag.config;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore.PgDistanceType;
import org.springframework.ai.vectorstore.pgvector.PgVectorStore.PgIndexType;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 雙資料來源：
 * - MySQL（spring.datasource，主要資料來源）：文件紀錄、對話記憶等業務資料
 * - PostgreSQL + pgvector（rag.vector.datasource）：只存向量，負責相似度檢索
 *
 * 向量資料來源標成 defaultCandidate = false，Spring Boot 的自動設定就不會把它當成主要
 * DataSource，MySQL 的 DataSource、JdbcTemplate 仍由自動設定建立。
 */
@Configuration
public class VectorStoreConfig {

    @Bean(defaultCandidate = false)
    @Qualifier("vectorDataSource")
    @ConfigurationProperties("rag.vector.datasource")
    HikariDataSource vectorDataSource() {
        return DataSourceBuilder.create().type(HikariDataSource.class).build();
    }

    @Bean
    PgVectorStore vectorStore(@Qualifier("vectorDataSource") DataSource vectorDataSource,
                              EmbeddingModel embeddingModel,
                              @Value("${rag.vector.dimensions}") int dimensions) {
        return PgVectorStore.builder(new JdbcTemplate(vectorDataSource), embeddingModel)
                .dimensions(dimensions)
                .distanceType(PgDistanceType.COSINE_DISTANCE)
                .indexType(PgIndexType.HNSW)
                .initializeSchema(true)
                .build();
    }
}
