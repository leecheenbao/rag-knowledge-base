package com.paul.rag.chat;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    public record ChatRequest(@NotBlank String question, @NotBlank String conversationId) {}

    /** retrievalQuery：實際拿去檢索的問題，追問時為改寫後的版本，方便確認改寫結果。 */
    public record ChatResponse(String answer, List<String> sources, String retrievalQuery) {}

    /** 一次回傳完整答案，並附上檢索到的來源文件（引用溯源）。 */
    @PostMapping
    public ChatResponse chat(@Valid @RequestBody ChatRequest request) {
        ChatService.Answer answer = chatService.ask(request.conversationId(), request.question());
        return new ChatResponse(answer.text(), answer.sources(), answer.retrievalQuery());
    }

    /**
     * SSE 串流回答，前端可逐字顯示。
     * 串流開始後已無法改 HTTP 狀態碼，所以錯誤改以 event: error 送出。
     */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(@RequestParam @NotBlank String question,
                                                @RequestParam @NotBlank String conversationId) {
        return chatService.stream(conversationId, question)
                .map(token -> ServerSentEvent.builder(token).build())
                .onErrorResume(e -> Flux.just(ServerSentEvent.builder(ApiErrorHandler.describe(e).message())
                        .event("error")
                        .build()));
    }
}
