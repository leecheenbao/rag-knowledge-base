package com.paul.rag.ingest;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * 文件匯入流程：解析（Tika）→ 切塊（Token）→ 標記來源 → 向量化寫入 pgvector → 文件紀錄寫入 MySQL。
 *
 * <p>pgvector 與 MySQL 是兩個資料庫，沒有共同交易，所以更新與刪除都安排成「中途失敗也不會讓文件消失」的順序：
 * <ul>
 *   <li>更新：先寫入新片段、再刪舊片段、最後更新紀錄。中途失敗最多是新舊片段暫時並存，重新更新一次即可。</li>
 *   <li>刪除：先刪片段、再刪紀錄。中途失敗紀錄還在，可以重試刪除，不會留下找不到主人的片段。</li>
 * </ul>
 */
@Service
public class DocumentIngestionService {

    /** 每個片段都帶這個 metadata，回答時才能引用來源。 */
    public static final String SOURCE_KEY = "source";
    /** 片段對應到 MySQL 文件紀錄的 id，刪除或更新文件時用來找出它的所有片段。 */
    public static final String DOCUMENT_ID_KEY = "documentId";

    private final VectorStore vectorStore;
    private final TokenTextSplitter splitter;
    private final DocumentRepository documentRepository;
    private final ChunkIndex chunkIndex;

    public DocumentIngestionService(VectorStore vectorStore, TokenTextSplitter splitter,
                                    DocumentRepository documentRepository, ChunkIndex chunkIndex) {
        this.vectorStore = vectorStore;
        this.splitter = splitter;
        this.documentRepository = documentRepository;
        this.chunkIndex = chunkIndex;
    }

    public record Ingested(String id, int chunks) {}

    public Ingested ingest(Resource resource, String sourceName, String contentType, long sizeBytes) {
        String documentId = UUID.randomUUID().toString();
        List<Document> chunks = chunk(resource, sourceName, documentId);
        vectorStore.add(chunks);
        documentRepository.save(documentId, sourceName, contentType, sizeBytes, chunks.size());
        return new Ingested(documentId, chunks.size());
    }

    /** 以新內容取代既有文件，文件 id 不變。@return 文件不存在時為 empty */
    public Optional<Ingested> replace(String documentId, Resource resource, String sourceName,
                                      String contentType, long sizeBytes) {
        if (documentRepository.findById(documentId).isEmpty()) {
            return Optional.empty();
        }
        // 先解析切塊：檔案有問題時直接失敗，舊內容完全不受影響
        List<Document> chunks = chunk(resource, sourceName, documentId);
        List<String> oldChunkIds = chunkIndex.chunkIdsOf(documentId);
        vectorStore.add(chunks);
        if (!oldChunkIds.isEmpty()) {
            vectorStore.delete(oldChunkIds);
        }
        documentRepository.update(documentId, sourceName, contentType, sizeBytes, chunks.size());
        return Optional.of(new Ingested(documentId, chunks.size()));
    }

    /** @return 文件不存在時為 false */
    public boolean delete(String documentId) {
        if (documentRepository.findById(documentId).isEmpty()) {
            return false;
        }
        List<String> chunkIds = chunkIndex.chunkIdsOf(documentId);
        if (!chunkIds.isEmpty()) {
            vectorStore.delete(chunkIds);
        }
        documentRepository.delete(documentId);
        return true;
    }

    public Optional<KnowledgeDocument> findByFileName(String fileName) {
        return documentRepository.findByFileName(fileName);
    }

    public List<KnowledgeDocument> listDocuments() {
        return documentRepository.findAll();
    }

    private List<Document> chunk(Resource resource, String sourceName, String documentId) {
        List<Document> chunks = splitter.apply(new TikaDocumentReader(resource).get());
        chunks.forEach(chunk -> {
            chunk.getMetadata().put(SOURCE_KEY, sourceName);
            chunk.getMetadata().put(DOCUMENT_ID_KEY, documentId);
        });
        return chunks;
    }
}
