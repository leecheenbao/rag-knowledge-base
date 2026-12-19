package com.paul.rag.retrieval;

import java.util.List;
import java.util.Objects;

import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

/**
 * 相對分數門檻：檢索結果只保留與第一名分數差距在 maxGapFromTop 以內的片段。
 *
 * <p>絕對門檻（similarity-threshold）擋得掉完全無關的片段，但擋不掉「有點像」的：
 * 問退貨運費時，員工手冊也有 0.43 分，會一起被交給模型並列進來源。
 * 正確片段通常大幅領先（例如 0.67 對 0.43），用「離第一名多遠」來判斷更可靠。
 *
 * <p>只包在問答檢索外層；文件寫入、刪除直接轉給原本的向量庫。
 */
public class RelativeScoreVectorStore implements VectorStore {

    private final VectorStore delegate;
    private final double maxGapFromTop;

    public RelativeScoreVectorStore(VectorStore delegate, double maxGapFromTop) {
        this.delegate = delegate;
        this.maxGapFromTop = maxGapFromTop;
    }

    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        return keepNearTop(delegate.similaritySearch(request));
    }

    List<Document> keepNearTop(List<Document> results) {
        double top = results.stream()
                .map(Document::getScore)
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .max()
                .orElse(Double.NaN);
        if (Double.isNaN(top)) {
            return results;
        }
        return results.stream()
                .filter(d -> d.getScore() == null || d.getScore() >= top - maxGapFromTop)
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
