package com.paul.rag.chat;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.paul.rag.ingest.DocumentIngestionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
        List<Message> history = chatMemory.get(conversationId);
        String retrievalQuery = standalone(question, history);

        ChatClientResponse response = chatClient.prompt()
                .messages(history)
                .user(retrievalQuery)
                .call()
                .chatClientResponse();

        String text = response.chatResponse().getResult().getOutput().getText();
        remember(conversationId, question, text);
        return new Answer(text, isNoAnswer(text) ? List.of() : sourcesOf(response), retrievalQuery);
    }

    /** 串流完整結束才寫入記憶；中途出錯（包含改寫失敗）則不寫入。 */
    public Flux<String> stream(String conversationId, String question) {
        StringBuilder full = new StringBuilder();
        return Flux.defer(() -> {
                    List<Message> history = chatMemory.get(conversationId);
                    return chatClient.prompt()
                            .messages(history)
                            .user(standalone(question, history))
                            .stream()
                            .content();
                })
                // 改寫是阻塞式的模型呼叫，不能佔用 Reactor 的事件執行緒
                .subscribeOn(Schedulers.boundedElastic())
                .doOnNext(full::append)
                .doOnComplete(() -> remember(conversationId, question, full.toString()));
    }

    /** 沒有歷史就是第一題，直接用原問題，省下一次模型呼叫。 */
    private String standalone(String question, List<Message> history) {
        if (history.isEmpty()) {
            return question;
        }
        String rewritten = queryTransformer.transform(new Query(question, history, Map.of())).text();
        log.info("追問改寫：「{}」→「{}」", question, rewritten);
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
