package com.paul.rag.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import com.paul.rag.ingest.DocumentIngestionService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

class ChatServiceTest {

    private final ChatMemory memory = MessageWindowChatMemory.builder().build();
    private final VectorStore vectorStore = mock(VectorStore.class);

    /**
     * 為什麼重要：模型呼叫失敗（模型未下載、服務斷線）時，問題若仍被寫入記憶，
     * 下一次提問會把失敗的舊問題一起帶進 prompt，模型就會答非所問。
     */
    @Test
    void failedCallDoesNotPolluteConversationMemory() {
        ChatService service = serviceWith(failingModel());

        assertThatThrownBy(() -> service.ask("u1", "特休要提前幾天申請？"))
                .isInstanceOf(NonTransientAiException.class);

        assertThat(memory.get("u1")).isEmpty();
    }

    /** 為什麼重要：多輪對話要能追問，成功的一問一答都必須留在記憶裡。 */
    @Test
    void successfulCallStoresQuestionAndAnswerForFollowUps() {
        ChatService service = serviceWith(modelReplying("三個工作天前。"));

        service.ask("u1", "特休要提前幾天申請？");

        assertThat(memory.get("u1")).extracting(m -> m.getText())
                .containsExactly("特休要提前幾天申請？", "三個工作天前。");
    }

    /** 為什麼重要：串流中途斷線代表使用者沒拿到完整答案，不能把半截答案當成對話歷史。 */
    @Test
    void failedStreamDoesNotPolluteConversationMemory() {
        ChatService service = serviceWith(failingModel());

        StepVerifier.create(service.stream("u1", "遠端工作一週幾天？"))
                .expectErrorSatisfies(e -> assertThat(e).hasRootCauseInstanceOf(NonTransientAiException.class))
                .verify();

        assertThat(memory.get("u1")).isEmpty();
    }

    /**
     * 為什麼重要：串流錯誤是以 SSE error 事件告訴前端，訊息必須指出是模型問題，
     * 而不是籠統的「系統錯誤」，否則無從排查。
     */
    @Test
    void streamErrorIsReportedAsModelErrorNotGenericFailure() {
        ChatService service = serviceWith(failingModel());

        StepVerifier.create(service.stream("u1", "遠端工作一週幾天？"))
                .expectErrorSatisfies(e -> assertThat(ApiErrorHandler.describe(e).code()).isEqualTo("AI_MODEL_ERROR"))
                .verify();
    }

    /** 為什麼重要：答案有依據時，使用者要能看到出處。 */
    @Test
    void answerBackedByKnowledgeBaseListsItsSources() {
        retrieves(new Document("特休需於三個工作天前申請", Map.of(DocumentIngestionService.SOURCE_KEY, "員工手冊.pdf")));
        ChatService service = serviceWith(modelReplying("三個工作天前。"));

        assertThat(service.ask("u1", "特休要提前幾天申請？").sources()).containsExactly("員工手冊.pdf");
    }

    /**
     * 為什麼重要：模型說「沒有相關資料」卻附上來源，會讓使用者以為答案出自那份文件。
     * 檢索到片段不代表答案用了它，查無資料時不應回傳任何來源。
     */
    @Test
    void noAnswerReturnsNoSourcesEvenIfSomethingWasRetrieved() {
        retrieves(new Document("特休需於三個工作天前申請", Map.of(DocumentIngestionService.SOURCE_KEY, "員工手冊.pdf")));
        ChatService service = serviceWith(modelReplying(ChatService.NO_ANSWER + "。"));

        assertThat(service.ask("u1", "年終獎金幾個月？").sources()).isEmpty();
    }

    private ChatService serviceWith(ChatModel model) {
        ChatClient client = ChatClient.builder(model)
                .defaultAdvisors(QuestionAnswerAdvisor.builder(vectorStore).build())
                .build();
        return new ChatService(client, memory);
    }

    private void retrieves(Document... docs) {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(docs));
    }

    private static ChatModel modelReplying(String answer) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(answer))));
            }
        };
    }

    private static ChatModel failingModel() {
        NonTransientAiException error = new NonTransientAiException("HTTP 404 - model 'qwen2.5:7b' not found");
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                throw error;
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.error(error);
            }
        };
    }
}
