package com.paul.rag.retrieval;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

/**
 * 混合檢索：向量檢索與關鍵字檢索各撈 topK 個候選，以 RRF（Reciprocal Rank Fusion）合併成 topK 個，交給 rerank 精排。
 *
 * <p>RRF 只看名次：每個片段的分數是 Σ 1 / (60 + 名次)。向量分數（cosine）與關鍵字分數（IDF 總和）尺度不同，
 * 不能直接相加，用名次合併就沒有這個問題；兩邊都排前面的片段會被推到最前面。
 */
public class HybridVectorStore implements VectorStore {

    private static final int RRF_K = 60;

    private final VectorStore delegate;
    private final KeywordSearch keywordSearch;

    public HybridVectorStore(VectorStore delegate, KeywordSearch keywordSearch) {
        this.delegate = delegate;
        this.keywordSearch = keywordSearch;
    }

    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        List<Document> vector = delegate.similaritySearch(request);
        List<Document> keyword = keywordSearch.search(request.getQuery(), request.getTopK());

        Map<String, Double> scores = new LinkedHashMap<>();
        Map<String, Document> docs = new LinkedHashMap<>();
        for (List<Document> ranked : List.of(vector, keyword)) {
            for (int i = 0; i < ranked.size(); i++) {
                Document d = ranked.get(i);
                scores.merge(d.getId(), 1.0 / (RRF_K + i + 1), Double::sum);
                docs.putIfAbsent(d.getId(), d);
            }
        }
        return scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()))
                .limit(request.getTopK())
                .map(e -> docs.get(e.getKey()))
                .toList();
    }

    @Override
    public void add(List<Document> documents) {
        delegate.add(documents);
    }

    @Override
    public void delete(List<String> idList) {
        delegate.delete(idList);
    }

    @Override
    public void delete(Filter.Expression filterExpression) {
        delegate.delete(filterExpression);
    }

    @Override
    public String getName() {
        return delegate.getName();
    }
}
