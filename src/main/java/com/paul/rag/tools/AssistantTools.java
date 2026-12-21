package com.paul.rag.tools;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.format.DateTimeParseException;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.paul.rag.ingest.DocumentRepository;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 給模型呼叫的工具（Function Calling）。知識庫檢索只能回答「文件內容」，
 * 「知識庫有哪些文件」「今天幾號」「服務是否正常」這類問題要查資料庫、時鐘或內部 API。
 *
 * <p>模型依 description 判斷何時呼叫，所以描述要寫清楚「用途」與「什麼問題該用」。
 * 工具不拋例外：外部服務失敗時回傳說明文字，讓模型據實回答，而不是讓整個問答失敗。
 */
public class AssistantTools {

    private final DocumentRepository documents;
    private final Clock clock;
    private final Map<String, String> healthEndpoints;
    private final RestClient http;

    /** @param healthEndpoints 服務名稱 → 健康檢查網址 */
    public AssistantTools(DocumentRepository documents, Clock clock, Map<String, String> healthEndpoints, Duration timeout) {
        this.documents = documents;
        this.clock = clock;
        this.healthEndpoints = healthEndpoints;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    public record DocumentInfo(String fileName, int chunkCount, String uploadedAt) {}

    @Tool(description = "列出知識庫目前收錄的所有文件（檔名、片段數、上傳時間）。使用者問知識庫有哪些文件、有幾份文件、某份文件是否已上傳時使用。")
    public List<DocumentInfo> listKnowledgeDocuments() {
        return documents.findAll().stream()
                .map(d -> new DocumentInfo(d.fileName(), d.chunkCount(), d.createdAt().toLocalDate().toString()))
                .toList();
    }

    @Tool(description = "查詢今天的日期與星期（台北時間）。問題需要今天日期、計算天數、判斷期限是否已過時使用。")
    public String today() {
        LocalDate date = LocalDate.now(clock);
        return date + "（" + date.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.TRADITIONAL_CHINESE) + "）";
    }

    @Tool(description = "計算今天（台北時間）到指定日期還有幾天，日期已過則為負數。問題問「還有幾天」「過了幾天」時使用，不要自己心算。")
    public String daysUntil(@ToolParam(description = "目標日期，格式 yyyy-MM-dd；使用者沒說年份時只傳 MM-dd，不要自己猜年份") String date) {
        try {
            // 模型會自己補錯年份（實測問「12 月 31 日」傳 2023-12-31），沒有年份就由程式補今年
            LocalDate target = date.length() == 5
                    ? MonthDay.parse("--" + date).atYear(LocalDate.now(clock).getYear())
                    : LocalDate.parse(date);
            return "今天 " + today() + " 到 " + target + " 相差 " + ChronoUnit.DAYS.between(LocalDate.now(clock), target) + " 天";
        } catch (DateTimeParseException e) {
            return "日期格式錯誤，請使用 yyyy-MM-dd 或 MM-dd，例如 2026-12-31、12-31";
        }
    }

    @Tool(description = "檢查問答系統相依的內部服務（rerank 重新排序服務、Ollama 模型服務）目前是否正常。使用者問系統或服務狀態時使用。")
    public Map<String, String> serviceStatus() {
        Map<String, String> status = new LinkedHashMap<>();
        healthEndpoints.forEach((name, url) -> status.put(name, check(url)));
        return status;
    }

    private String check(String url) {
        try {
            http.get().uri(url).retrieve().toBodilessEntity();
            return "正常";
        } catch (RuntimeException e) {
            return "無法連線（" + e.getClass().getSimpleName() + "）";
        }
    }
}
