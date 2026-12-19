package com.paul.rag.retrieval;

import java.util.List;

/** 為片段重新打分的模型（cross-encoder）。 */
public interface Reranker {

    /** @return 每個片段在 texts 中的位置與相關度分數（0–1，越高越相關） */
    List<Rank> rerank(String query, List<String> texts);

    record Rank(int index, double score) {}
}
