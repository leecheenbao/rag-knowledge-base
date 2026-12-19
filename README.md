# rag-knowledge-base

以 **Spring Boot 4 + Spring AI 2** 打造的 RAG 知識庫後端：上傳文件 → 解析切塊 → 向量化存入 pgvector → 依問題檢索相關片段，交給 LLM 產生附引用來源的答案，支援 SSE 串流與多輪對話。

## 技術棧

| 類別 | 使用 |
|---|---|
| 框架 | Java 17、Spring Boot 4.2、Spring AI 2.1 |
| LLM / Embedding | Ollama（`qwen2.5:7b` / `nomic-embed-text`），可換 OpenAI、通義千問 |
| 向量資料庫 | PostgreSQL + pgvector（HNSW、cosine） |
| 文件解析 | Apache Tika（PDF、Word、TXT、HTML…） |
| 部署 | Docker Compose |

## 架構

```
上傳文件 ─► TikaDocumentReader ─► TokenTextSplitter ─► 標記 source ─► Embedding ─► pgvector
                                                                                     │
提問 ─► ChatClient ─► MessageChatMemoryAdvisor（多輪上下文）                           │
                   ─► QuestionAnswerAdvisor（檢索 top-k 片段）◄────────────────────────┘
                   ─► LLM ─► 答案 + 引用來源 / SSE 串流
```

## 快速開始

```bash
docker compose up -d                 # 啟動 pgvector 與 Ollama
mvn spring-boot:run                  # 首次啟動會自動下載模型（約 5GB）
```

```bash
# 上傳文件
curl -F "file=@員工手冊.pdf" http://localhost:8080/api/documents

# 提問（回傳答案與來源）
curl -H "Content-Type: application/json" \
     -d '{"question":"請假要提前幾天申請？","conversationId":"u1"}' \
     http://localhost:8080/api/chat

# SSE 串流
curl -N "http://localhost:8080/api/chat/stream?question=請假規定&conversationId=u1"
```

## 路線圖

- [x] 文件上傳、解析、切塊、向量化
- [x] RAG 問答與引用來源
- [x] SSE 串流回應
- [x] 多輪對話記憶（in-memory），模型呼叫成功後才寫入，失敗不污染對話
- [x] 查無資料時不回傳來源
- [x] AI 服務錯誤轉為明確錯誤碼（502 / 503），串流錯誤以 SSE `event: error` 送出
- [ ] 對話記憶改存 Redis，設定 TTL
- [ ] 限流、熔斷、重試、逾時（Resilience4j）
- [ ] 請求追蹤 ID 與 Prompt / 回應日誌溯源、敏感資料遮罩
- [ ] Function Calling 工具（例如查詢資料庫、呼叫內部 API）
- [ ] 多模型切換與負載平衡（Ollama / OpenAI / 通義千問）
- [ ] 混合檢索（關鍵字 + 向量）與 rerank
- [ ] 文件更新／刪除時同步向量資料
- [ ] 檢索品質評估（命中率、答案忠實度）
