package com.paul.rag.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import com.paul.rag.ingest.DocumentRepository;
import com.paul.rag.ingest.KnowledgeDocument;
import org.junit.jupiter.api.Test;

class AssistantToolsTest {

    private final DocumentRepository documents = mock(DocumentRepository.class);
    private final Clock taipeiClock = Clock.fixed(Instant.parse("2026-12-21T17:00:00Z"), ZoneId.of("Asia/Taipei"));

    /**
     * 為什麼重要：伺服器時區常是 UTC，台北凌晨 1 點時 UTC 還是前一天。
     * 問「今天幾號、還剩幾天」時差一天，期限類的答案就全錯。
     */
    @Test
    void todayUsesTaipeiDateNotServerUtcDate() {
        AssistantTools tools = new AssistantTools(documents, taipeiClock, Map.of(), Duration.ofSeconds(1));

        assertThat(tools.today()).isEqualTo("2026-12-22（星期二）");
    }

    /** 為什麼重要：7B 模型心算日期常差一天（實測 12/22 到 12/31 答 8 天），天數必須由程式計算。 */
    @Test
    void daysUntilCountsCalendarDaysFromTaipeiToday() {
        AssistantTools tools = new AssistantTools(documents, taipeiClock, Map.of(), Duration.ofSeconds(1));

        assertThat(tools.daysUntil("2026-12-31")).endsWith("相差 9 天");
        assertThat(tools.daysUntil("2026-12-20")).endsWith("相差 -2 天");
    }

    /** 為什麼重要：模型自己補年份會補錯（實測補成 2023 年，答出 1087 天），沒說年份時一律以今年計算。 */
    @Test
    void dateWithoutYearMeansThisYear() {
        AssistantTools tools = new AssistantTools(documents, taipeiClock, Map.of(), Duration.ofSeconds(1));

        assertThat(tools.daysUntil("12-31")).endsWith("相差 9 天");
    }

    /** 為什麼重要：模型可能傳錯格式，工具丟例外會讓整個回答失敗，要回傳可修正的說明讓模型重試。 */
    @Test
    void badDateFormatIsExplainedNotThrown() {
        AssistantTools tools = new AssistantTools(documents, taipeiClock, Map.of(), Duration.ofSeconds(1));

        assertThat(tools.daysUntil("12月31日")).startsWith("日期格式錯誤");
    }

    /** 為什麼重要：「知識庫有哪些文件」只能查 MySQL 紀錄回答，向量檢索找不到這種問題的答案。 */
    @Test
    void listsDocumentsFromRepository() {
        when(documents.findAll()).thenReturn(List.of(
                new KnowledgeDocument("1", "員工手冊.pdf", "application/pdf", 100, 1, LocalDateTime.of(2026, 12, 19, 13, 25))));
        AssistantTools tools = new AssistantTools(documents, taipeiClock, Map.of(), Duration.ofSeconds(1));

        assertThat(tools.listKnowledgeDocuments())
                .containsExactly(new AssistantTools.DocumentInfo("員工手冊.pdf", 1, "2026-12-19"));
    }

    /**
     * 為什麼重要：工具丟出例外會讓整個問答失敗；服務掛掉時正是使用者最需要問「服務正常嗎」的時候，
     * 必須回報「無法連線」讓模型據實回答。
     */
    @Test
    void unreachableServiceIsReportedNotThrown() {
        AssistantTools tools = new AssistantTools(documents, taipeiClock,
                Map.of("rerank 服務", "http://localhost:1/health"), Duration.ofMillis(500));

        assertThat(tools.serviceStatus()).hasEntrySatisfying("rerank 服務", s -> assertThat(s).startsWith("無法連線"));
    }
}
