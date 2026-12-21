package com.paul.rag.retrieval;

import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

/**
 * 兩階段檢索：向量搜尋先撈較多候選（召回），再由 cross-encoder 逐一比對問題與片段重新打分（精排），
 * 只保留分數達 minScore 的前 topK 個。
 *
 * <p>Embedding 是把問題和片段「各自」轉成向量再比方向，只能看出主題像不像；
 * cross-encoder 把兩者放在一起讀，能判斷片段是否真的回答了問題，因此更準，但也更慢，
 * 所以只用在少量候選上。
 *
 * <p>rerank 服務無法使用時，改走 fallback（向量分數＋相對門檻），問答不中斷。
 */
public class RerankingVectorStore implements VectorStore {

    private static final Logger log = LoggerFactory.getLogger(RerankingVectorStore.class);

    private final VectorStore delegate;
    private final Reranker reranker;
    private final int candidates;
    private final double minScore;
    private final VectorStore fallback;
    private final Function<String, Predicate<Document>> alwaysKeep;

    /**
     * @param alwaysKeep 依問題產生「即使 rerank 分數低也要保留」的判斷，例如片段完整包含問題中的罕見專有名詞
     */
    public RerankingVectorStore(VectorStore delegate, Reranker reranker, int candidates, double minScore,
                                VectorStore fallback, Function<String, Predicate<Document>> alwaysKeep) {
        this.delegate = delegate;
        this.reranker = reranker;
        this.candidates = candidates;
        this.minScore = minScore;
        this.fallback = fallback;
        this.alwaysKeep = alwaysKeep;
    }

    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        List<Document> found = delegate.similaritySearch(
                SearchRequest.from(request).topK(Math.max(candidates, request.getTopK())).build());
        if (found.isEmpty()) {
            return found;
        }

        List<Reranker.Rank> ranks;
        try {
            ranks = reranker.rerank(request.getQuery(), found.stream().map(Document::getText).toList());
        } catch (RuntimeException e) {
            log.warn("rerank 服務無法使用，改用向量分數：{}", e.getMessage());
            return fallback.similaritySearch(request);
        }

        Predicate<Document> keep = alwaysKeep.apply(request.getQuery());
        return ranks.stream()
                .filter(r -> r.score() >= minScore || keep.test(found.get(r.index())))
                .sorted(Comparator.comparingDouble(Reranker.Rank::score).reversed())
                .limit(request.getTopK())
                .map(r -> found.get(r.index()).mutate().score(r.score()).build())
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
