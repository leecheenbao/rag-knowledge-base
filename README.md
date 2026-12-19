# rag-knowledge-base

以 **Spring Boot 4 + Spring AI 2** 打造的 RAG 知識庫後端：上傳文件 → 解析切塊 → 向量化存入 pgvector → 依問題檢索相關片段，交給 LLM 產生附引用來源的答案，支援 SSE 串流與多輪對話。

## 技術棧

| 類別 | 使用 |
|---|---|
| 框架 | Java 17、Spring Boot 4.2、Spring AI 2.1 |
| LLM / Embedding | Ollama（`qwen2.5:7b` / 多語言 embedding `bge-m3`，1024 維），可換 OpenAI、通義千問 |
| 業務資料庫 | MySQL 8.4：文件紀錄、對話記憶（JDBC） |
| 向量資料庫 | PostgreSQL + pgvector（HNSW、cosine），獨立資料來源 |
| 文件解析 | Apache Tika（PDF、Word、TXT、HTML…） |
| 部署 | Docker Compose |

## 架構

```
上傳文件 ─► TikaDocumentReader ─► TokenTextSplitter ─► 標記 source / documentId ─► Embedding ─► pgvector
                                                    └─► 文件紀錄 ─► MySQL                         │
                                                                                                │
提問 ─► ChatService ─► 讀取對話歷史（MySQL）                                                     │
                    ─► QuestionAnswerAdvisor（檢索 top-k 片段）◄─────────────────────────────────┘
                    ─► LLM ─► 答案 + 引用來源 / SSE 串流
                    ─► 呼叫成功後才寫入對話歷史（MySQL）
```

## 快速開始

```bash
docker compose up -d mysql postgres  # MySQL（主機 3307 埠）與 pgvector
ollama serve                         # 建議用本機版 Ollama（Mac 可用 GPU）；或 docker compose up -d ollama
mvn spring-boot:run                  # 首次啟動會自動下載模型（約 5GB）；8080 被占用時加 -Dspring-boot.run.arguments=--server.port=8081
```

```bash
# 上傳文件
curl -F "file=@員工手冊.pdf" http://localhost:8080/api/documents

# 列出知識庫文件（來自 MySQL）
curl http://localhost:8080/api/documents

# 提問（回傳答案與來源）
curl -H "Content-Type: application/json" \
     -d '{"question":"請假要提前幾天申請？","conversationId":"u1"}' \
     http://localhost:8080/api/chat

# SSE 串流
curl -N "http://localhost:8080/api/chat/stream?question=請假規定&conversationId=u1"
```

## 檢索品質評估

`eval/questions.json` 是一組固定測試題（有答案題 + 知識庫外題），`eval/retrieval_eval.py` 會對知識庫目前的內容逐題檢查向量檢索能否找到正確片段：

```bash
python3 eval/retrieval_eval.py --threshold 0.4
```

以 `samples/員工手冊.pdf` 加上一份 3 頁中文履歷評估的結果：

| 設定 | 有答案題命中率 |
|---|---|
| nomic-embed-text、500 token、門檻 0.5 | 相關片段分數與無關片段擠在 0.40–0.51，排序錯誤 |
| bge-m3、500 token、只認英文標點、門檻 0.5 | 7/11 |
| bge-m3、500 token、加入中文標點、捨棄短片段、門檻 0.4 | **11/11**（最低命中分數 0.464） |
| bge-m3、200 token、重疊 40 token | 片段開頭出現亂碼：中文字被拆成多個 token，重疊從字中間切開 |

知識庫外的題目（例如「年終獎金幾個月」）仍會以約 0.51 的分數撈到員工手冊，無法單靠門檻排除，改由系統提示詞要求模型回答「知識庫中沒有相關資料」，並在此時不回傳來源。

## 路線圖

- [x] 文件上傳、解析、切塊、向量化
- [x] RAG 問答與引用來源
- [x] SSE 串流回應
- [x] 多輪對話記憶存 MySQL（重啟不遺失），模型呼叫成功後才寫入，失敗不污染對話
- [x] 文件紀錄存 MySQL，片段以 documentId 對應
- [x] 查無資料時不回傳來源
- [x] AI 服務錯誤轉為明確錯誤碼（502 / 503），串流錯誤以 SSE `event: error` 送出
- [x] 多語言 embedding（bge-m3）、中文斷句切塊、檢索命中率評估腳本
- [ ] 對話記憶加上 Redis 快取與過期清理
- [ ] 限流、熔斷、重試、逾時（Resilience4j）
- [ ] 請求追蹤 ID 與 Prompt / 回應日誌溯源、敏感資料遮罩
- [ ] Function Calling 工具（例如查詢資料庫、呼叫內部 API）
- [ ] 多模型切換與負載平衡（Ollama / OpenAI / 通義千問）
- [ ] 混合檢索（關鍵字 + 向量）與 rerank
- [ ] 文件更新／刪除時同步向量資料
- [ ] 答案忠實度評估（目前 7B 模型偶有張冠李戴、夾雜簡體字）
