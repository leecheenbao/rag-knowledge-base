package com.paul.rag.ingest;

import java.util.List;
import java.util.UUID;

import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * 文件匯入流程：解析（Tika）→ 切塊（Token）→ 標記來源 → 向量化寫入 pgvector → 文件紀錄寫入 MySQL。
 */
@Service
public class DocumentIngestionService {

    /** 每個片段都帶這個 metadata，回答時才能引用來源。 */
    public static final String SOURCE_KEY = "source";
    /** 片段對應到 MySQL 文件紀錄的 id，之後刪除或更新文件時用來找出它的所有片段。 */
    public static final String DOCUMENT_ID_KEY = "documentId";

    private final VectorStore vectorStore;
    private final TokenTextSplitter splitter;
    private final DocumentRepository documentRepository;

    public DocumentIngestionService(VectorStore vectorStore, TokenTextSplitter splitter,
                                    DocumentRepository documentRepository) {
        this.vectorStore = vectorStore;
        this.splitter = splitter;
        this.documentRepository = documentRepository;
    }

    /** @return 寫入向量庫的片段數 */
    public int ingest(Resource resource, String sourceName, String contentType, long sizeBytes) {
        String documentId = UUID.randomUUID().toString();
        List<Document> parsed = new TikaDocumentReader(resource).get();
        List<Document> chunks = splitter.apply(parsed);
        chunks.forEach(chunk -> {
            chunk.getMetadata().put(SOURCE_KEY, sourceName);
            chunk.getMetadata().put(DOCUMENT_ID_KEY, documentId);
        });
        vectorStore.add(chunks);
        documentRepository.save(documentId, sourceName, contentType, sizeBytes, chunks.size());
        return chunks.size();
    }

    public List<KnowledgeDocument> listDocuments() {
        return documentRepository.findAll();
    }
}
