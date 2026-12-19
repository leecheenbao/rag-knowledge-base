package com.paul.rag.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.ByteArrayResource;

class DocumentIngestionServiceTest {

    private final VectorStore vectorStore = mock(VectorStore.class);
    private final DocumentRepository repository = mock(DocumentRepository.class);
    private final DocumentIngestionService service = new DocumentIngestionService(
            vectorStore, TokenTextSplitter.builder().withChunkSize(100).build(), repository);

    /**
     * 為什麼重要：回答時的「引用來源」完全靠每個片段身上的 source metadata。
     * 只要有一個片段沒帶到，使用者就無法追溯答案出處。
     */
    @Test
    void everyChunkCarriesItsSourceFileNameForCitation() {
        int chunks = service.ingest(textFile(longText()), "員工手冊.pdf", "application/pdf", 1024);

        List<Document> stored = capturedDocuments();
        assertThat(stored).hasSize(chunks);
        assertThat(stored).allSatisfy(doc ->
                assertThat(doc.getMetadata()).containsEntry(DocumentIngestionService.SOURCE_KEY, "員工手冊.pdf"));
    }

    /**
     * 為什麼重要：整份長文件若只存成一個向量，檢索時會稀釋語意、
     * 也可能超過 embedding 模型的長度上限，所以長文件必須被切成多塊。
     */
    @Test
    void longDocumentIsSplitIntoMultipleChunks() {
        int chunks = service.ingest(textFile(longText()), "long.txt", "text/plain", 1024);

        assertThat(chunks).isGreaterThan(1);
        assertThat(capturedDocuments()).hasSize(chunks);
    }

    /**
     * 為什麼重要：MySQL 的文件紀錄是之後刪除、更新文件的依據，
     * 紀錄的 id 必須和每個向量片段的 documentId 一致，片段數也要對得上，
     * 否則刪除文件時會留下找不到主人的孤兒向量。
     */
    @Test
    void documentRecordIsLinkedToItsChunksByDocumentId() {
        int chunks = service.ingest(textFile(longText()), "員工手冊.pdf", "application/pdf", 2048);

        ArgumentCaptor<String> id = ArgumentCaptor.forClass(String.class);
        verify(repository).save(id.capture(), eq("員工手冊.pdf"), eq("application/pdf"), eq(2048L), eq(chunks));
        assertThat(capturedDocuments()).allSatisfy(doc ->
                assertThat(doc.getMetadata()).containsEntry(DocumentIngestionService.DOCUMENT_ID_KEY, id.getValue()));
    }

    @SuppressWarnings("unchecked")
    private List<Document> capturedDocuments() {
        ArgumentCaptor<List<Document>> captor = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(captor.capture());
        return captor.getValue();
    }

    private static ByteArrayResource textFile(String content) {
        return new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "test.txt";
            }
        };
    }

    private static String longText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 60; i++) {
            sb.append("第 ").append(i).append(" 條：員工請假需於三日前提出申請，並經主管核准後方可生效。\n");
        }
        return sb.toString();
    }
}
