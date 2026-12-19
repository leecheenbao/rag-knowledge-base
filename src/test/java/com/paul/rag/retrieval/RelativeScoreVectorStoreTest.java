package com.paul.rag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

class RelativeScoreVectorStoreTest {

    private final VectorStore delegate = mock(VectorStore.class);
    private final RelativeScoreVectorStore store = new RelativeScoreVectorStore(delegate, 0.1);

    /**
     * 為什麼重要：問退貨運費時，員工手冊也有 0.43 分、過得了絕對門檻 0.4，
     * 會被交給模型並列進來源，讓使用者誤以為答案也出自員工手冊。
     * 分數遠落後第一名的片段必須被排除。
     */
    @Test
    void dropsChunksFarBehindTheTopResult() {
        returns(doc("退貨政策", 0.670), doc("員工手冊", 0.435), doc("履歷", 0.379));

        assertThat(texts()).containsExactly("退貨政策");
    }

    /**
     * 為什麼重要：同一個答案可能分散在相鄰的幾個片段（例如一段經歷被切成兩塊），
     * 分數相近的片段都要留下，模型才看得到完整內容。
     */
    @Test
    void keepsChunksCloseToTheTopResult() {
        returns(doc("雷火經歷上半", 0.680), doc("雷火經歷下半", 0.620), doc("無關", 0.450));

        assertThat(texts()).containsExactly("雷火經歷上半", "雷火經歷下半");
    }

    /** 為什麼重要：文件匯入也經過向量庫，包一層過濾不能影響寫入。 */
    @Test
    void writesGoStraightToTheUnderlyingStore() {
        List<Document> docs = List.of(new Document("片段"));

        store.add(docs);

        verify(delegate).add(docs);
    }

    private void returns(Document... docs) {
        when(delegate.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(docs));
    }

    private List<String> texts() {
        return store.similaritySearch(SearchRequest.builder().query("q").build()).stream()
                .map(Document::getText)
                .toList();
    }

    private static Document doc(String text, double score) {
        return Document.builder().text(text).score(score).build();
    }
}
