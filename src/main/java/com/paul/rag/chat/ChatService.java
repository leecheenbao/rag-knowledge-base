package com.paul.rag.chat;

import java.util.List;
import java.util.Objects;

import com.paul.rag.ingest.DocumentIngestionService;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * 問答服務。對話記憶由這裡自行管理，而不是交給 MessageChatMemoryAdvisor：
 * advisor 會在呼叫模型「之前」就把問題寫進記憶，模型呼叫失敗時問題仍會留下，
 * 污染後續對話。這裡改成「呼叫成功後」才把問題與答案一起寫入。
 */
@Service
public class ChatService {

    /** 系統提示詞要求模型在查無資料時回答這句話，用來判斷是否該回傳來源。 */
    public static final String NO_ANSWER = "知識庫中沒有相關資料";

    private final ChatClient chatClient;
    private final ChatMemory chatMemory;

    public ChatService(ChatClient chatClient, ChatMemory chatMemory) {
        this.chatClient = chatClient;
        this.chatMemory = chatMemory;
    }

    public record Answer(String text, List<String> sources) {}

    public Answer ask(String conversationId, String question) {
        ChatClientResponse response = chatClient.prompt()
                .messages(chatMemory.get(conversationId))
                .user(question)
                .call()
                .chatClientResponse();

        String text = response.chatResponse().getResult().getOutput().getText();
        remember(conversationId, question, text);
        return new Answer(text, isNoAnswer(text) ? List.of() : sourcesOf(response));
    }

    /** 串流完整結束才寫入記憶；中途出錯則不寫入。 */
    public Flux<String> stream(String conversationId, String question) {
        StringBuilder full = new StringBuilder();
        return chatClient.prompt()
                .messages(chatMemory.get(conversationId))
                .user(question)
                .stream()
                .content()
                .doOnNext(full::append)
                .doOnComplete(() -> remember(conversationId, question, full.toString()));
    }

    private void remember(String conversationId, String question, String answer) {
        chatMemory.add(conversationId, List.of(new UserMessage(question), new AssistantMessage(answer)));
    }

    private static boolean isNoAnswer(String text) {
        return text != null && text.contains(NO_ANSWER);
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
