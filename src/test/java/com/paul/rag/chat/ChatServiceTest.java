package com.paul.rag.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import com.paul.rag.ingest.DocumentIngestionService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.rag.Query;
import org.springframework.ai.rag.preretrieval.query.transformation.QueryTransformer;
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
    private final QueryTransformer rewriter = mock(QueryTransformer.class);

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

    /**
     * 為什麼重要：「那如果是瑕疵品呢？」這種追問本身沒有主題，直接拿去檢索會撈到不相關的文件。
     * 有對話歷史時，必須用改寫後的獨立問題去檢索；但記憶裡要留使用者的原話，對話紀錄才真實。
     */
    @Test
    void followUpIsRewrittenBeforeRetrievalButMemoryKeepsOriginalQuestion() {
        memory.add("u1", List.of(new UserMessage("退貨的運費誰要付？"), new AssistantMessage("非瑕疵品需自付。")));
        when(rewriter.transform(any(Query.class))).thenReturn(new Query("瑕疵品退貨的運費由誰負擔？"));
        retrieves(new Document("因商品瑕疵退貨，運費由本公司負擔", Map.of(DocumentIngestionService.SOURCE_KEY, "退貨政策.txt")));
        ChatService service = serviceWith(modelReplying("由公司負擔。"));

        ChatService.Answer answer = service.ask("u1", "那如果是瑕疵品呢？");

        ArgumentCaptor<SearchRequest> search = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore).similaritySearch(search.capture());
        assertThat(search.getValue().getQuery()).isEqualTo("瑕疵品退貨的運費由誰負擔？");
        assertThat(answer.retrievalQuery()).isEqualTo("瑕疵品退貨的運費由誰負擔？");
        assertThat(memory.get("u1")).extracting(m -> m.getText()).contains("那如果是瑕疵品呢？");
    }

    /** 為什麼重要：第一題沒有上下文可用，改寫只會多花一次模型呼叫（本機約數秒）。 */
    @Test
    void firstQuestionIsNotRewritten() {
        ChatService service = serviceWith(modelReplying("三個工作天前。"));

        ChatService.Answer answer = service.ask("u1", "特休要提前幾天申請？");

        verify(rewriter, never()).transform(any());
        assertThat(answer.retrievalQuery()).isEqualTo("特休要提前幾天申請？");
    }

    /**
     * 為什麼重要：模型有時在正確答案後面補一句「知識庫中沒有相關資料的部分則不予回答」，
     * 若因此判定為查無資料而清空來源，使用者就看不到正確答案的出處。
     */
    @Test
    void answerMentioningNoAnswerPhraseLaterStillKeepsSources() {
        retrieves(new Document("轉帳付款退款約需七個工作天", Map.of(DocumentIngestionService.SOURCE_KEY, "退貨政策.txt")));
        ChatService service = serviceWith(modelReplying("約需七個工作天。" + ChatService.NO_ANSWER + "的部分則不予回答。"));

        assertThat(service.ask("u1", "轉帳退款要多久？").sources()).containsExactly("退貨政策.txt");
    }

    private ChatService serviceWith(ChatModel model) {
        ChatClient client = ChatClient.builder(model)
                .defaultAdvisors(QuestionAnswerAdvisor.builder(vectorStore).build())
                .build();
        return new ChatService(client, memory, rewriter);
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
