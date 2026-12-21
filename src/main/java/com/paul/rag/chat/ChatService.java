package com.paul.rag.chat;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.paul.rag.ingest.DocumentIngestionService;
import com.paul.rag.trace.SensitiveDataMasker;
import com.paul.rag.trace.TraceIdFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

/**
 * 問答服務。
 *
 * <p>對話記憶由這裡自行管理，而不是交給 MessageChatMemoryAdvisor：
 * advisor 會在呼叫模型「之前」就把問題寫進記憶，模型呼叫失敗時問題仍會留下，
 * 污染後續對話。這裡改成「呼叫成功後」才把問題與答案一起寫入。
 *
 * <p>有對話歷史時，會先把追問改寫成獨立問題再檢索（見 QueryRewriteConfig）；
 * 記憶中仍保存使用者的原始問題。
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    /** 系統提示詞要求模型在查無資料時回答這句話，用來判斷是否該回傳來源。 */
    public static final String NO_ANSWER = "知識庫中沒有相關資料";

    private final ChatClient chatClient;
    private final ChatMemory chatMemory;
    private final QueryTransformer queryTransformer;

    public ChatService(ChatClient chatClient, ChatMemory chatMemory, QueryTransformer queryTransformer) {
        this.chatClient = chatClient;
        this.chatMemory = chatMemory;
        this.queryTransformer = queryTransformer;
    }

    /** @param retrievalQuery 實際拿去檢索的問題；第一題就是原問題，追問則是改寫後的獨立問題 */
    public record Answer(String text, List<String> sources, String retrievalQuery) {}

    public Answer ask(String conversationId, String question) {
        long start = System.currentTimeMillis();
        List<Message> history = chatMemory.get(conversationId);
        String retrievalQuery = standalone(question, history);

        ChatClientResponse response = chatClient.prompt()
                .messages(history)
                .user(retrievalQuery)
                .call()
                .chatClientResponse();

        String text = response.chatResponse().getResult().getOutput().getText();
        remember(conversationId, question, text);
        logExchange(conversationId, question, retrievalQuery, chunksOf(response), text, start);
        return new Answer(text, isNoAnswer(text) ? List.of() : sourcesOf(response), retrievalQuery);
    }

    /** 串流完整結束才寫入記憶；中途出錯（包含改寫失敗）則不寫入。 */
    public Flux<String> stream(String conversationId, String question) {
        long start = System.currentTimeMillis();
        StringBuilder full = new StringBuilder();
        String[] retrievalQuery = {question};
        // 串流在其他執行緒執行，MDC 不會跟過去；在請求執行緒先取出追蹤 ID，寫日誌時再放回去
        String traceId = MDC.get(TraceIdFilter.MDC_KEY);
        return Flux.defer(() -> {
                    try (var ignored = MDC.putCloseable(TraceIdFilter.MDC_KEY, traceId)) {
                        List<Message> history = chatMemory.get(conversationId);
                        retrievalQuery[0] = standalone(question, history);
                        return chatClient.prompt()
                                .messages(history)
                                .user(retrievalQuery[0])
                                .stream()
                                .content();
                    }
                })
                // 改寫是阻塞式的模型呼叫，不能佔用 Reactor 的事件執行緒
                .subscribeOn(Schedulers.boundedElastic())
                .doOnNext(full::append)
                .doOnComplete(() -> {
                    remember(conversationId, question, full.toString());
                    try (var ignored = MDC.putCloseable(TraceIdFilter.MDC_KEY, traceId)) {
                        // 串流模式拿不到檢索結果的 context，片段欄位記為 -
                        logExchange(conversationId, question, retrievalQuery[0], "-", full.toString(), start);
                    }
                });
    }

    /**
     * 每次問答一行日誌，用追蹤 ID 串起「問題 → 檢索用的問題 → 交給模型的片段 → 答案」，
     * 回答有誤時可以判斷是檢索沒找到、還是模型沒照資料回答。個資先遮罩。
     */
    private static void logExchange(String conversationId, String question, String retrievalQuery,
                                    String chunks, String answer, long start) {
        log.info("問答 conversation={} ms={} question=「{}」 retrieval=「{}」 chunks={} answer=「{}」",
                conversationId, System.currentTimeMillis() - start, SensitiveDataMasker.mask(question),
                SensitiveDataMasker.mask(retrievalQuery), chunks, SensitiveDataMasker.mask(answer));
    }

    /** 交給模型的片段：來源檔名＋片段 id 前 8 碼，可回頭到 vector_store 查原文。 */
    @SuppressWarnings("unchecked")
    private static String chunksOf(ChatClientResponse response) {
        Object docs = response.context().get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS);
        if (!(docs instanceof List<?> list)) {
            return "[]";
        }
        return ((List<Document>) list).stream()
                .map(d -> d.getMetadata().get(DocumentIngestionService.SOURCE_KEY) + "#" + d.getId().substring(0, 8))
                .toList()
                .toString();
    }

    /** 沒有歷史就是第一題，直接用原問題，省下一次模型呼叫。 */
    private String standalone(String question, List<Message> history) {
        if (history.isEmpty()) {
            return question;
        }
        String rewritten = queryTransformer.transform(new Query(question, history, Map.of())).text();
        log.info("追問改寫：「{}」→「{}」", SensitiveDataMasker.mask(question), SensitiveDataMasker.mask(rewritten));
        return rewritten;
    }

    private void remember(String conversationId, String question, String answer) {
        chatMemory.add(conversationId, List.of(new UserMessage(question), new AssistantMessage(answer)));
    }

    /**
     * 只有答案「以」查無資料開頭才視為查無資料。模型有時會在正確答案後面
     * 多補一句「知識庫中沒有相關資料的部分則不予回答」，不能因此把來源清空。
     */
    private static boolean isNoAnswer(String text) {
        return text != null && text.strip().startsWith(NO_ANSWER);
    }

    /** 檢索到、且被交給模型的片段來源。 */
    @SuppressWarnings("unchecked")
    private static List<String> sourcesOf(ChatClientResponse response) {
        Object docs = response.context().get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS);
        if (!(docs instanceof List<?> list)) {
            return List.of();
        }
        return ((List<Document>) list).stream()
                .map(d -> (String) d.getMetadata().get(DocumentIngestionService.SOURCE_KEY))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }
}
