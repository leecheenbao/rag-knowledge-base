package com.paul.rag.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.ByteArrayResource;

class DocumentIngestionServiceTest {

    private final VectorStore vectorStore = mock(VectorStore.class);
    private final DocumentRepository repository = mock(DocumentRepository.class);
    private final ChunkIndex chunkIndex = mock(ChunkIndex.class);
    private final DocumentIngestionService service = new DocumentIngestionService(
            vectorStore, TokenTextSplitter.builder().withChunkSize(100).build(), repository, chunkIndex);

    private final KnowledgeDocument existing = new KnowledgeDocument(
            "doc-1", "員工手冊.pdf", "application/pdf", 1024, 2, LocalDateTime.now());

    /**
     * 為什麼重要：回答時的「引用來源」完全靠每個片段身上的 source metadata。
     * 只要有一個片段沒帶到，使用者就無法追溯答案出處。
     */
    @Test
    void everyChunkCarriesItsSourceFileNameForCitation() {
        int chunks = service.ingest(textFile(longText()), "員工手冊.pdf", "application/pdf", 1024).chunks();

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
        int chunks = service.ingest(textFile(longText()), "long.txt", "text/plain", 1024).chunks();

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
        int chunks = service.ingest(textFile(longText()), "員工手冊.pdf", "application/pdf", 2048).chunks();

        ArgumentCaptor<String> id = ArgumentCaptor.forClass(String.class);
        verify(repository).save(id.capture(), eq("員工手冊.pdf"), eq("application/pdf"), eq(2048L), eq(chunks));
        assertThat(capturedDocuments()).allSatisfy(doc ->
                assertThat(doc.getMetadata()).containsEntry(DocumentIngestionService.DOCUMENT_ID_KEY, id.getValue()));
    }

    /**
     * 為什麼重要：文件更新後若舊片段還在，檢索會同時撈到新舊兩版，答出已作廢的規定。
     * 而且必須「先寫新、再刪舊」：反過來的話，寫入新片段失敗時這份文件會整個消失。
     */
    @Test
    void replaceAddsNewChunksBeforeDeletingOnlyTheOldOnes() {
        when(repository.findById("doc-1")).thenReturn(Optional.of(existing));
        when(chunkIndex.chunkIdsOf("doc-1")).thenReturn(List.of("old-a", "old-b"));

        int chunks = service.replace("doc-1", textFile(longText()), "員工手冊.pdf", "application/pdf", 4096).orElseThrow().chunks();

        InOrder order = inOrder(vectorStore, repository);
        order.verify(vectorStore).add(anyList());
        order.verify(vectorStore).delete(List.of("old-a", "old-b"));
        order.verify(repository).update("doc-1", "員工手冊.pdf", "application/pdf", 4096L, chunks);
        assertThat(capturedDocuments()).allSatisfy(doc ->
                assertThat(doc.getMetadata()).containsEntry(DocumentIngestionService.DOCUMENT_ID_KEY, "doc-1"));
    }

    /** 為什麼重要：新檔案解析失敗（例如壞掉的 PDF）時，舊內容必須原封不動，知識庫不能因此少一份文件。 */
    @Test
    void replaceWithUnreadableFileLeavesOldContentUntouched() {
        when(repository.findById("doc-1")).thenReturn(Optional.of(existing));
        ByteArrayResource broken = new ByteArrayResource(new byte[0]) {
            @Override
            public java.io.InputStream getInputStream() throws java.io.IOException {
                throw new java.io.IOException("壞掉的檔案");
            }
        };

        assertThatThrownBy(() -> service.replace("doc-1", broken, "員工手冊.pdf", "application/pdf", 1)).isInstanceOf(RuntimeException.class);
        verify(vectorStore, never()).delete(anyList());
        verify(repository, never()).update(any(), any(), any(), anyLong(), anyInt());
    }

    /**
     * 為什麼重要：只刪 MySQL 紀錄的話，片段還留在向量庫，已刪除的文件仍會被檢索並列為來源。
     * 先刪片段再刪紀錄，中途失敗時紀錄還在，可以重試，不會留下孤兒片段。
     */
    @Test
    void deleteRemovesChunksBeforeRecord() {
        when(repository.findById("doc-1")).thenReturn(Optional.of(existing));
        when(chunkIndex.chunkIdsOf("doc-1")).thenReturn(List.of("old-a", "old-b"));

        assertThat(service.delete("doc-1")).isTrue();

        InOrder order = inOrder(vectorStore, repository);
        order.verify(vectorStore).delete(List.of("old-a", "old-b"));
        order.verify(repository).delete("doc-1");
    }

    /** 為什麼重要：刪除不存在的文件要讓 API 回 404，而不是默默成功、讓呼叫端以為刪掉了。 */
    @Test
    void deleteUnknownDocumentReportsNotFound() {
        when(repository.findById("nope")).thenReturn(Optional.empty());

        assertThat(service.delete("nope")).isFalse();
        verify(vectorStore, never()).delete(anyList());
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
