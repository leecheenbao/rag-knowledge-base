package com.paul.rag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

class HybridVectorStoreTest {

    private final VectorStore vector = mock(VectorStore.class);
    private final KeywordSearch keyword = mock(KeywordSearch.class);
    private final HybridVectorStore store = new HybridVectorStore(vector, keyword);

    /**
     * 為什麼重要：問「Swagger 用在哪裡」時，向量檢索一個候選都沒有過門檻，
     * 只有關鍵字檢索找得到；關鍵字獨有的片段必須進入候選，rerank 才有機會看到它。
     */
    @Test
    void includesChunksFoundOnlyByKeyword() {
        when(vector.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        when(keyword.search(anyString(), anyInt())).thenReturn(List.of(doc("swagger", 1.9)));

        assertThat(search(4)).containsExactly("swagger");
    }

    /**
     * 為什麼重要：兩種檢索都排前面的片段最可能是答案，要排第一；
     * 同一片段兩邊都撈到時只能出現一次，否則會佔掉 rerank 與 prompt 的名額。
     */
    @Test
    void chunkFoundByBothRanksFirstAndAppearsOnce() {
        when(vector.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc("a", 0.7), doc("both", 0.6)));
        when(keyword.search(anyString(), anyInt())).thenReturn(List.of(doc("both", 3.0), doc("k", 2.0)));

        assertThat(search(4)).containsExactly("both", "a", "k");
    }

    /** 為什麼重要：合併後的候選數要受 topK 限制，rerank 的耗時與候選數成正比。 */
    @Test
    void mergedResultIsLimitedToTopK() {
        when(vector.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc("a", 0.7), doc("b", 0.6)));
        when(keyword.search(anyString(), anyInt())).thenReturn(List.of(doc("c", 3.0), doc("d", 2.0)));

        assertThat(search(3)).hasSize(3);
    }

    private List<String> search(int topK) {
        return store.similaritySearch(SearchRequest.builder().query("q").topK(topK).build()).stream()
                .map(Document::getId).toList();
    }

    private static Document doc(String id, double score) {
        return Document.builder().id(id).text("片段 " + id).score(score).build();
    }
}
