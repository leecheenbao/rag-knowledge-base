package com.paul.rag.ingest;

import static org.assertj.core.api.Assertions.assertThat;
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
    private final DocumentIngestionService service = new DocumentIngestionService(
            vectorStore, TokenTextSplitter.builder().withChunkSize(100).build());

    /**
     * 為什麼重要：回答時的「引用來源」完全靠每個片段身上的 source metadata。
     * 只要有一個片段沒帶到，使用者就無法追溯答案出處。
     */
    @Test
    void everyChunkCarriesItsSourceFileNameForCitation() {
        int chunks = service.ingest(textFile(longText()), "員工手冊.pdf");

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
        int chunks = service.ingest(textFile(longText()), "long.txt");

        assertThat(chunks).isGreaterThan(1);
        assertThat(capturedDocuments()).hasSize(chunks);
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
