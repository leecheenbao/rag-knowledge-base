package com.paul.rag.ingest;

import java.util.List;

import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(SplitterConfig.ChunkProperties.class)
class SplitterConfig {

    /**
     * 斷句標點：TokenTextSplitter 預設只認英文的 . ? ! 與換行，
     * 中文句號、問號、驚嘆號、分號不在其中，中文長句會被從中間切斷。
     */
    static final List<Character> PUNCTUATION_MARKS =
            List.of('.', '?', '!', '\n', '。', '？', '！', '；');

    /**
     * @param size              每塊最多幾個 token
     * @param overlap           相鄰兩塊重疊的 token 數，避免一段內容剛好被切在邊界而兩邊都不完整
     * @param minChunkSizeChars 至少累積這麼多字元後，才在最後一個標點處斷開
     * @param minLengthToEmbed  短於此長度的片段（例如單獨一行 mailto 連結）直接丟棄
     */
    @ConfigurationProperties("rag.chunk")
    record ChunkProperties(int size, int overlap, int minChunkSizeChars, int minLengthToEmbed) {
    }

    @Bean
    TokenTextSplitter tokenTextSplitter(ChunkProperties chunk) {
        return TokenTextSplitter.builder()
                .withChunkSize(chunk.size())
                .withChunkOverlap(chunk.overlap())
                .withMinChunkSizeChars(chunk.minChunkSizeChars())
                .withMinChunkLengthToEmbed(chunk.minLengthToEmbed())
                .withPunctuationMarks(PUNCTUATION_MARKS)
                .build();
    }
}
