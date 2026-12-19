package com.paul.rag.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;

class SplitterConfigTest {

    private static final SplitterConfig.ChunkProperties SMALL_CHUNKS =
            new SplitterConfig.ChunkProperties(60, 0, 20, 20);

    /**
     * 為什麼重要：片段若從句子中間切斷，前後兩塊都只有半句話，
     * 向量無法代表完整語意，檢索分數會下降。中文句子必須在「。」等中文標點處斷開。
     */
    @Test
    void chineseTextIsSplitAtSentenceBoundaries() {
        List<Document> chunks = split(new SplitterConfig().tokenTextSplitter(SMALL_CHUNKS));

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks.subList(0, chunks.size() - 1))
                .allSatisfy(chunk -> assertThat(chunk.getText()).endsWith("。"));
    }

    /** 對照組：證明上一個測試真的依賴中文標點設定，而不是剛好切對。 */
    @Test
    void defaultSplitterWithoutChinesePunctuationCutsMidSentence() {
        TokenTextSplitter defaults = TokenTextSplitter.builder()
                .withChunkSize(60).withMinChunkSizeChars(20).withMinChunkLengthToEmbed(20).build();

        assertThat(split(defaults)).anySatisfy(chunk -> assertThat(chunk.getText()).doesNotEndWith("。"));
    }

    /** 為什麼重要：PDF 中單獨一行的連結（例如 mailto）若自成一塊，會佔掉檢索名額卻沒有內容。 */
    @Test
    void fragmentsShorterThanMinimumAreDropped() {
        TokenTextSplitter splitter = new SplitterConfig().tokenTextSplitter(SMALL_CHUNKS);

        assertThat(splitter.apply(List.of(new Document("mailto:a@b.co")))).isEmpty();
    }

    private static List<Document> split(TokenTextSplitter splitter) {
        String text = "員工請假需於三個工作天前提出申請並經主管核准。".repeat(12);
        return splitter.apply(List.of(new Document(text)));
    }
}
