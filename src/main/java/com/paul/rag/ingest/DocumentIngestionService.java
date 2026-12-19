package com.paul.rag.ingest;

import java.util.List;

import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * 文件匯入流程：解析（Tika）→ 切塊（Token）→ 標記來源 → 向量化並寫入向量庫。
 */
@Service
public class DocumentIngestionService {

    /** 每個片段都帶這個 metadata，回答時才能引用來源。 */
    public static final String SOURCE_KEY = "source";

    private final VectorStore vectorStore;
    private final TokenTextSplitter splitter;

    public DocumentIngestionService(VectorStore vectorStore, TokenTextSplitter splitter) {
        this.vectorStore = vectorStore;
        this.splitter = splitter;
    }

    /** @return 寫入向量庫的片段數 */
    public int ingest(Resource resource, String sourceName) {
        List<Document> parsed = new TikaDocumentReader(resource).get();
        List<Document> chunks = splitter.apply(parsed);
        chunks.forEach(chunk -> chunk.getMetadata().put(SOURCE_KEY, sourceName));
        vectorStore.add(chunks);
        return chunks.size();
    }
}
