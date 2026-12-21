package com.paul.rag.tools;

import com.paul.rag.trace.SensitiveDataMasker;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.validation.constraints.NotBlank;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工具助理：模型依問題決定呼叫哪個工具（列出知識庫文件、查今天日期、檢查內部服務狀態）。
 *
 * <p>刻意與知識庫問答（/api/chat）分開：在 qwen2.5:7b 上把工具掛進 RAG 問答，
 * 忠實度評估從 12/12 掉到 10/12（模型開始在拒答後補充推測），日期題也偶爾不呼叫工具。
 * 分開後 RAG 的回答規則不受影響，工具的提示也能寫得專一。
 */
@RestController
@RequestMapping("/api/assistant")
public class AssistantController {

    private static final String SYSTEM_PROMPT = """
            你是知識庫系統的管理助理，只能依照工具回傳的結果回答，使用繁體中文。
            問題與知識庫文件清單、今天日期、服務狀態有關時，一定要先呼叫對應的工具，不可自行推測。
            工具無法回答的問題，回答「這個問題請改用知識庫問答 /api/chat」。
            """;

    private static final Logger log = LoggerFactory.getLogger(AssistantController.class);

    private final ChatClient chatClient;

    /** ChatClient.Builder 是 prototype bean，這裡拿到的是獨立的一份，不會影響 RAG 問答的設定。 */
    public AssistantController(ChatClient.Builder builder, AssistantTools tools) {
        this.chatClient = builder.defaultSystem(SYSTEM_PROMPT).defaultTools(tools).build();
    }

    public record AssistantRequest(@NotBlank String question) {}

    public record AssistantResponse(String answer) {}

    @PostMapping
    public AssistantResponse ask(@Valid @RequestBody AssistantRequest request) {
        long start = System.currentTimeMillis();
        String answer = chatClient.prompt().user(request.question()).call().content();
        log.info("工具助理 ms={} question=「{}」 answer=「{}」", System.currentTimeMillis() - start,
                SensitiveDataMasker.mask(request.question()), SensitiveDataMasker.mask(answer));
        return new AssistantResponse(answer);
    }
}
