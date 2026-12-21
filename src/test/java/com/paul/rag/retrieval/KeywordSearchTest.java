package com.paul.rag.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class KeywordSearchTest {

    /**
     * 為什麼重要：中文沒有空白分詞，整句拿去比對幾乎不會命中；切成二字詞，「晶華」「尾牙」這類詞才比得到。
     * 英文專有名詞要保留整個單字且不分大小寫，「zookeeper」「Zookeeper」都要命中。
     */
    @Test
    void splitsChineseIntoBigramsAndKeepsEnglishWordsWhole() {
        assertThat(KeywordSearch.terms("誰會用 Zookeeper？"))
                .containsExactlyInAnyOrder("zookeeper", "誰會", "會用");
    }

    /** 為什麼重要：單一中文字（例如「的」「是」）幾乎每個片段都有，納入只會製造雜訊。 */
    @Test
    void ignoresSingleCharacters() {
        assertThat(KeywordSearch.terms("是 A 的")).isEmpty();
    }
}
