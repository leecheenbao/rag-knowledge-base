package com.paul.rag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.web.client.ResourceAccessException;

class RerankingVectorStoreTest {

    private final VectorStore delegate = mock(VectorStore.class);
    private final Reranker reranker = mock(Reranker.class);
    private final VectorStore fallback = mock(VectorStore.class);
    private final RerankingVectorStore store = new RerankingVectorStore(delegate, reranker, 10, 0.1, fallback,
            query -> doc -> false);

    private final SearchRequest request = SearchRequest.builder().query("退貨運費誰付？").topK(2).build();

    /**
     * 為什麼重要：rerank 的價值在於糾正向量分數的排序。向量搜尋把「主題像」的員工手冊排第一，
     * cross-encoder 判斷真正回答問題的是退貨政策，交給模型的必須是 rerank 後的順序。
     */
    @Test
    void ordersByRerankScoreNotVectorScore() {
        candidates(doc("員工手冊", 0.52), doc("退貨政策", 0.50), doc("履歷", 0.45));
        ranks(new Reranker.Rank(1, 0.95), new Reranker.Rank(0, 0.30), new Reranker.Rank(2, 0.20));

        List<Document> result = store.similaritySearch(request);

        assertThat(result).extracting(Document::getText).containsExactly("退貨政策", "員工手冊");
        assertThat(result.get(0).getScore()).isEqualTo(0.95);
    }

    /**
     * 為什麼重要：知識庫外的問題（例如年終獎金）向量分數仍可能過 0.4，
     * 必須靠 rerank 分數擋掉，模型才會回答「沒有相關資料」而不是硬湊答案。
     */
    @Test
    void dropsCandidatesBelowMinRerankScore() {
        candidates(doc("員工手冊", 0.51), doc("退貨政策", 0.48));
        ranks(new Reranker.Rank(0, 0.04), new Reranker.Rank(1, 0.01));

        assertThat(store.similaritySearch(request)).isEmpty();
    }

    /**
     * 為什麼重要：cross-encoder 對技能清單這類非句子內容打分偏低（「接觸過 MongoDB Dubbo Zookeeper」
     * 問「誰會用 Zookeeper」只得 0.006），完整包含問題中罕見專有名詞的片段必須保留，否則答不出來。
     */
    @Test
    void keepsLowScoringChunkThatContainsRareExactTerm() {
        RerankingVectorStore withRule = new RerankingVectorStore(delegate, reranker, 10, 0.1, fallback,
                query -> doc -> doc.getText().contains("Zookeeper"));
        candidates(doc("接觸過 MongoDB Dubbo Zookeeper", 0.45), doc("負責體育 APP 後端", 0.44));
        ranks(new Reranker.Rank(0, 0.006), new Reranker.Rank(1, 0.003));

        assertThat(withRule.similaritySearch(request)).extracting(Document::getText)
                .containsExactly("接觸過 MongoDB Dubbo Zookeeper");
    }

    /** 為什麼重要：只撈 topK 個就 rerank，排在第 5 名之後的正確片段永遠沒機會被救回來。 */
    @Test
    void retrievesMoreCandidatesThanTopKForReranking() {
        candidates(doc("片段", 0.5));
        ranks(new Reranker.Rank(0, 0.9));

        store.similaritySearch(request);

        ArgumentCaptor<SearchRequest> wide = ArgumentCaptor.forClass(SearchRequest.class);
        verify(delegate).similaritySearch(wide.capture());
        assertThat(wide.getValue().getTopK()).isEqualTo(10);
        assertThat(wide.getValue().getQuery()).isEqualTo("退貨運費誰付？");
    }

    /** 為什麼重要：rerank 是獨立服務，它掛掉時問答要降級成向量檢索，而不是整個失敗。 */
    @Test
    void fallsBackToVectorRetrievalWhenRerankServiceIsDown() {
        candidates(doc("退貨政策", 0.66));
        when(reranker.rerank(any(), anyList())).thenThrow(new ResourceAccessException("Connection refused"));
        List<Document> vectorOnly = List.of(doc("退貨政策", 0.66));
        when(fallback.similaritySearch(request)).thenReturn(vectorOnly);

        assertThat(store.similaritySearch(request)).isEqualTo(vectorOnly);
    }

    private void candidates(Document... docs) {
        when(delegate.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(docs));
    }

    private void ranks(Reranker.Rank... ranks) {
        when(reranker.rerank(eq("退貨運費誰付？"), anyList())).thenReturn(List.of(ranks));
    }

    private static Document doc(String text, double score) {
        return Document.builder().text(text).score(score).build();
    }
}
