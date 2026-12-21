# rag-knowledge-base

以 **Spring Boot 4 + Spring AI 2** 打造的 RAG 知識庫後端：上傳文件 → 解析切塊 → 向量化存入 pgvector → 依問題檢索相關片段，交給 LLM 產生附引用來源的答案，支援 SSE 串流與多輪對話。

## 技術棧

| 類別 | 使用 |
|---|---|
| 框架 | Java 17、Spring Boot 4.2、Spring AI 2.1 |
| LLM / Embedding | Ollama（`qwen2.5:7b` / 多語言 embedding `bge-m3`，1024 維），可換 OpenAI、通義千問 |
| 業務資料庫 | MySQL 8.4：文件紀錄、對話記憶（JDBC） |
| 快取 | Redis 7：對話記憶快取（TTL 30 分鐘），MySQL 仍是唯一資料來源 |
| 向量資料庫 | PostgreSQL + pgvector（HNSW、cosine），獨立資料來源 |
| Rerank | `BAAI/bge-reranker-v2-m3` cross-encoder（Python 小服務，API 相容 HuggingFace TEI） |
| 文件解析 | Apache Tika（PDF、Word、TXT、HTML…） |
| 部署 | Docker Compose |

## 架構

```
上傳文件 ─► TikaDocumentReader ─► TokenTextSplitter ─► 標記 source / documentId ─► Embedding ─► pgvector
                                                    └─► 文件紀錄 ─► MySQL                         │
                                                                                                │
提問 ─► ChatService ─► 讀取對話歷史（MySQL）                                                     │
                    ─► 有歷史時改寫追問 ─► 向量檢索 10 個候選 ◄──────────────────────────────────────┘
                    ─► rerank 重新打分，取前 4 個（服務掛掉時改用向量分數＋相對門檻）
                    ─► LLM ─► 答案 + 引用來源 / SSE 串流
                    ─► 呼叫成功後才寫入對話歷史（MySQL）
```

## 快速開始

```bash
docker compose up -d mysql postgres redis  # MySQL（主機 3307 埠）、pgvector、Redis
ollama serve                         # 建議用本機版 Ollama（Mac 可用 GPU）；或 docker compose up -d ollama
(cd reranker && python3.12 -m venv .venv && .venv/bin/pip install -r requirements.txt \
  && .venv/bin/uvicorn app:app --port 8082)   # rerank 服務，首次啟動下載模型約 2.2GB；不啟動也能問答，只是不做 rerank
mvn spring-boot:run                  # 首次啟動會自動下載模型（約 5GB）；8080 被占用時加 -Dspring-boot.run.arguments=--server.port=8081
```

```bash
# 上傳文件（同名文件已存在時回 409，要更新請用 PUT）
curl -F "file=@員工手冊.pdf" http://localhost:8080/api/documents

# 列出知識庫文件（來自 MySQL）
curl http://localhost:8080/api/documents

# 更新文件內容（id 不變，舊片段一併移除）
curl -X PUT -F "file=@員工手冊-v2.pdf" http://localhost:8080/api/documents/{id}

# 刪除文件與它的所有片段
curl -X DELETE http://localhost:8080/api/documents/{id}

# 提問（回傳答案與來源）
curl -H "Content-Type: application/json" \
     -d '{"question":"請假要提前幾天申請？","conversationId":"u1"}' \
     http://localhost:8080/api/chat

# SSE 串流
curl -N "http://localhost:8080/api/chat/stream?question=請假規定&conversationId=u1"

# 工具助理（Function Calling：文件清單、日期、服務狀態）
curl -H "Content-Type: application/json" -d '{"question":"距離 12 月 31 日還有幾天？"}' \
     http://localhost:8080/api/assistant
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

### 追問改寫（query rewriting）

「那如果是瑕疵品呢？」這類追問本身沒有主題，直接拿去檢索會撈到不相關的文件。有對話歷史時，先用 Spring AI 的 `CompressionQueryTransformer`（繁體中文提示詞、溫度 0）把追問結合歷史改寫成獨立問題再檢索；第一題不改寫，記憶中保存原始問題。API 回應的 `retrievalQuery` 欄位可看到實際用來檢索的問題。

| 追問 | 改寫後 |
|---|---|
| 那如果是瑕疵品呢？ | 如果商品有瑕疵需要退貨，退貨的運費誰要付？ |
| 那病假呢？ | 病假需要提前幾天申請？ |
| 那他在雷火呢？ | 李慶寶在雷火期間做了什麼？ |

`eval/followup_eval.py` 以 6 組追問評估（透過 API）：

| | 正確文件在來源中 | 來源只有正確文件 | 追問平均耗時 |
|---|---|---|---|
| 改寫前 | 5/6 | 3/6 | 18.2s |
| 改寫後 | 6/6 | 2/6 | 25.3s（多一次模型呼叫） |
| 改寫後 + 相對門檻 0.15 | 6/6 | **5/6** | 20.9s |

改寫後正確文件在每一題都排第一且大幅領先（0.55–0.71，第二名 ≤ 0.52），但絕對門檻 0.4 仍讓分數 0.40–0.52 的其他文件混入來源。

### 相對分數門檻

`RelativeScoreVectorStore` 包在問答檢索外層，只保留與第一名分數差距在 `rag.retrieval.max-gap-from-top` 以內的片段（文件寫入不受影響）。差距的選擇要同時看兩支評估：

| 差距 | 單題檢索命中（retrieval_eval） | 追問來源精準（followup_eval） |
|---|---|---|
| 不設（只有改寫） | 11/11 | 2/6 |
| 0.05 | 7/11 | — |
| 0.10 | 9/11（漏掉分數非第一的必要片段） | — |
| **0.15** | **11/11** | **5/6** |

剩下 1 題（出差簽核）第一、二名差 0.145，落在 0.15 內；再收緊就會開始漏掉必要片段，要進一步改善需 rerank。

### Rerank（兩階段檢索）

向量檢索是把問題與片段「各自」轉成向量再比方向，只看得出主題像不像；cross-encoder 把問題與片段放在一起讀，能判斷片段是否真的回答了問題。做法是向量檢索先撈 10 個候選（召回），再由 `bge-reranker-v2-m3` 重新打分（精排），取分數達 `rag.rerank.min-score` 的前 4 個。

| | 單題檢索命中 | 知識庫外正確拒答 | 追問來源只有正確文件 |
|---|---|---|---|
| 向量 + 相對門檻 0.15 | 11/11 | 0/2 | 5/6 |
| **+ rerank** | **11/11** | **2/2** | **6/6** |

- **min-score 選 0.02**：rerank 分數分得很開。最低的有效命中 0.075（奔騰科技），知識庫外問題的最高分只有 0.002；設 0.1 會漏掉 1 題。
- **知識庫外問題終於擋得掉**：「年終獎金」「停車位」的向量分數約 0.51，任何向量門檻都擋不掉；rerank 給 0.002 以下。
- **代價**：rerank 9 個片段約 2.2 秒（M4 GPU、fp16）。
- **降級**：rerank 服務無法連線時記錄警告，改用向量分數＋相對門檻，問答不中斷；`rag.rerank.enabled: false` 可關閉。

### 答案忠實度（防幻覺）

檢索找對了，模型仍可能編答案：員工手冊有「遠端工作」一章、但沒寫誰核准，問「遠端工作要誰核准？」時，模型會借用特休章節的「直屬主管核准」作答，還列出員工手冊當來源，看起來很可信。`eval/grounding_eval.py` 用 12 題透過 API 測：7 題資料裡有答案（防止過度拒答），5 題主題相關但資料沒寫答案（必須回答「知識庫中沒有相關資料」）。

| | 有答案題答對 | 相關但沒答案題正確拒答 |
|---|---|---|
| Spring AI 內建英文問答範本 | 7/7 | 1/5 |
| **自訂繁中範本 + 回答溫度 0** | **7/7** | **5/5** |

- **回答溫度設 0**：Ollama 預設約 0.8，同一題這次答、下次拒答，評估結果無法比較。
- **範本是比出來的**：用固定的檢索結果直接呼叫模型，一次比較多個版本。只叫模型「找不到就拒答」會過度拒答（有答案題掉到 4/7）；有效的是規則放在資料前、問題放最後，先要它找出相關句子並說明「答案不必和問題用字相同」，再加上「每條規定只適用於所在章節」。
- **限制**：題目少（12 題）且範本是在這組題目上挑出來的，有過度貼合的風險；換模型或換文件要重新評估。追問改寫偶爾仍會輸出簡體字，目前不影響檢索結果。

## 對話記憶：Redis 快取與過期清理

每次提問都要讀出整段對話歷史（改寫追問、組 prompt 各一次），寫入時再讀一次。對話記憶因此在 MySQL 外包一層 Redis 快取（`CachedChatMemoryRepository`）：

- **讀**：先查 Redis，沒有才查 MySQL 並回填；**寫**：先寫 MySQL，成功後更新 Redis。進行中的對話，讀取都不必查資料庫。
- **快取過期**：每段對話一個 key，每次讀寫都重設 30 分鐘 TTL，閒置的對話自動移出快取。
- **資料過期清理**：`ChatMemoryCleanup` 每天凌晨 3 點刪除 MySQL 中最後一則訊息超過 30 天的對話，並清掉對應快取。
- **Redis 掛掉**：記錄警告，直接讀寫 MySQL，問答不中斷（實測 Redis 停機時照常回答）。

**實測抓到的資料遺失問題**：Spring AI 寫入對話記憶時，是「讀出歷史＋新一輪」**整段覆蓋** MySQL。Redis 短暫失聯時，那一輪只寫進 MySQL，快取還是舊的；恢復後若讀到舊快取，下一輪就會用舊歷史覆蓋 MySQL，失聯期間的對話被刪掉（實測 6 則變回 6 則而不是 8 則）。處理方式：

1. Redis 設定為不寫入磁碟，重啟後一定是空的。
2. 某段對話的快取更新失敗後，記錄在應用程式記憶體中，之後該對話一律略過快取讀 MySQL，直到快取再次更新成功。

限制：第 2 點只在單一應用程式實例內有效，多台共用 Redis 時需改用版本號等機制。

## 文件更新與刪除

pgvector 與 MySQL 沒有共同交易，所以操作順序安排成中途失敗也不會讓文件消失：

- **更新**（`PUT`）：先解析新檔（壞檔直接失敗、舊內容不動）→ 寫入新片段 → 刪除舊片段 → 更新紀錄。中途失敗最多是新舊片段暫時並存，重新更新即可。
- **刪除**（`DELETE`）：先刪片段再刪紀錄。中途失敗紀錄還在，可以重試，不會留下沒有主人的片段。
- **重複上傳**：同名文件回 409，避免同一份內容的片段出現兩次。

實測：把退貨運費從 150 元改成 200 元後 `PUT`，向量庫只剩新版片段，問答回答 200 元；刪除文件後片段與紀錄都歸零。

### 混合檢索（關鍵字 + 向量）

向量檢索對專有名詞、產品名、代碼很弱：問「Swagger 用在哪裡？」時，沒有任何片段的向量分數過 0.4。`HybridVectorStore` 讓向量與關鍵字各撈 10 個候選，以 RRF（Reciprocal Rank Fusion，只看名次，兩種分數尺度不同也能合併）合併後交給 rerank。

- **中文關鍵字**：PostgreSQL 內建全文檢索不切中文，pg_trgm 以三個字為單位、二字詞（如「晶華」）比不到。改用 Lucene CJKAnalyzer 的做法：中文切成二字詞、英文保留整個單字，以 BM25 的 IDF 加權（`KeywordSearch`）。資料量大時應改用 Elasticsearch / OpenSearch 搭配中文分詞器。
- **專有名詞保留規則**：關鍵字找到了，rerank 卻把它刷掉。cross-encoder 對技能清單這種非句子內容打分很低（「接觸過 MongoDB Dubbo Zookeeper」問 Zookeeper 只得 0.006）。問題中的英文專有名詞只出現在少數片段（IDF ≥ 1.0）、且片段完整包含時，即使 rerank 分數低也保留。常見詞（如 Java）不適用。

| 20 題（`retrieval_eval.py --rerank [--hybrid]`） | 有答案題命中 | 知識庫外正確拒答 |
|---|---|---|
| 向量 + rerank | 14/17 | 3/3 |
| **混合 + rerank** | **17/17** | **3/3** |

新增的 6 題以專有名詞提問（Zookeeper、Nacos、Jenkins、Swagger、Google OAuth、MongoDB），另加 1 題知識庫外的「有用過 Kafka 嗎？」確認保留規則不會誤撈。限制：檢索找到片段不代表一定答得出來，「李慶寶會用 Zookeeper 嗎？」仍回答查無資料，因為履歷只寫「接觸過」，嚴格的回答規則不把它當成「會用」。

### Function Calling 工具助理

知識庫檢索只能回答文件內容。「知識庫有哪些文件」「還有幾天」「服務正常嗎」這類問題要查資料庫、時鐘或內部 API。`/api/assistant` 讓模型依問題自行決定呼叫哪個工具（`AssistantTools`）：

| 工具 | 資料來源 | 用途 |
|---|---|---|
| `listKnowledgeDocuments` | MySQL | 知識庫文件清單 |
| `today` / `daysUntil` | 台北時區時鐘 | 今天日期、相差天數 |
| `serviceStatus` | 內部 API（rerank `/health`、Ollama `/api/version`） | 相依服務是否正常 |

設計取捨（都有實測依據）：

- **與 RAG 問答分開**：把工具掛進 `/api/chat`，即使回答規則一字未改，忠實度評估也從 12/12 掉到 10/12（模型拒答後又補充推測），日期題偶爾不呼叫工具。7B 模型同時兼顧「嚴格依參考資料」與「主動呼叫工具」會互相干擾，所以分成兩個端點。
- **計算交給程式**：模型心算 12/22 到 12/31 答 8 天（應為 9 天），所以加了 `daysUntil`。問題沒說年份時，模型會自己補成 2023 年，所以工具接受 `MM-dd`，由程式補今年。
- **工具不拋例外**：服務連不上時回傳「無法連線」，讓模型據實回答，而不是讓整個請求失敗。

### 請求追蹤 ID 與日誌溯源、個資遮罩

- **追蹤 ID**：`TraceIdFilter` 為每個請求產生 ID（上游已帶 `X-Request-Id` 就沿用），放進 MDC 讓每行日誌都帶上，也回傳在回應標頭。只接受英數與連字號，防止有人用換行偽造日誌行。SSE 串流在其他執行緒執行，MDC 不會跟過去，所以先在請求執行緒取出 ID，寫日誌時再放回去。
- **問答溯源**：每次問答寫一行日誌，內容是「問題 → 檢索用的問題 → 交給模型的片段（來源＃片段 id）→ 答案 → 耗時」。回答錯誤時，可以分辨是檢索沒找到，還是模型沒照資料回答。
- **個資遮罩**：寫入日誌前遮罩身分證、手機、Email、卡號（`SensitiveDataMasker`），金額、天數、年份等一般數字保留。只遮罩日誌，不改動回給使用者的內容。

```
INFO [gw-demo-001] ChatService : 追問改寫：「那病假呢？我信箱 [EMAIL]」→「……」
INFO [gw-demo-001] ChatService : 問答 conversation=tr-17427 ms=8418 question=「那病假呢？我信箱 [EMAIL]」 retrieval=「……」 chunks=[員工手冊.pdf#0b2c…] answer=「……」
```

限制：對話記憶（MySQL、Redis）仍保存原文，因為追問改寫需要完整上下文。正式環境應另外處理保存期限與存取權限（目前 30 天清除）。

### 限流、熔斷、重試、逾時

先實測故障情境，再決定每一層放在哪裡。用假的 Ollama（回 503 或接受連線後不回應）與卡住的 rerank 注入故障：

| 情境 | 加入前 | 加入後 |
|---|---|---|
| Ollama 一直回 503 | 280 秒後仍在重試（第 5 次，間隔 2s→10s→50s→3 分鐘） | 重試一次，1.96 秒回 503 |
| Ollama 連續失敗 | 每個請求都要等重試用完 | 5 次失敗後熔斷，之後 0.01 秒回 `AI_CIRCUIT_OPEN`，不再打 Ollama |
| Ollama 卡住不回應 | 無限期等待（沒有設定逾時） | 讀取逾時後回 503 |
| rerank 卡住 | 每個請求先等 10 秒逾時才降級 | 5 次逾時後熔斷，直接降級為向量分數（實測 4.8s → 1.3s，答案不變） |
| 單一 IP 狂送請求 | 全部進到模型 | 每分鐘 20 次，超過回 429＋`Retry-After` |

| 機制 | 放在哪裡 | 為什麼 |
|---|---|---|
| 限流 | `RateLimitFilter`（Resilience4j RateLimiter，依 IP） | 只限會呼叫模型的 `/api/chat`、`/api/assistant`；用 `getRemoteAddr` 而非可偽造的 `X-Forwarded-For` |
| 熔斷（模型） | `CircuitBreakerAdvisor`，透過 `ChatClientCustomizer` 掛在所有 ChatClient 最外層 | 問答、追問改寫、工具助理、檢索時的 embedding 都受保護；串流也適用 |
| 熔斷（rerank） | `CircuitBreakingReranker` 包住 `HttpReranker` | 斷開時丟例外，沿用既有的降級路徑 |
| 重試 | **Spring AI 內建 `spring.ai.retry`**，不另加 Resilience4j Retry | 兩層重試會讓次數相乘。Spring AI 的重試只包單次模型呼叫、只重試暫時性錯誤；Resilience4j 只能包整個問答（連改寫、檢索一起重做） |
| 逾時 | HTTP 用戶端 `spring.http.clients.read-timeout`，不另加 TimeLimiter | 呼叫是同步的，TimeLimiter 需要改成非同步，逾時後原本的 HTTP 請求也不會被取消 |

其他取捨：
- `NonTransientAiException`（例如內容太長）不計入失敗率，否則幾個壞請求就會把所有人擋掉。
- 實測發現 `spring.ai.retry.max-attempts` 實際是「重試次數」：設 2 會呼叫 3 次。
- 限流狀態存在單一 JVM，多台部署要改用 Redis。
- 評估腳本短時間內會送出超過 20 次請求，跑評估時請放寬限流：`--rag.resilience.rate-limit.limit=1000`。

## 路線圖

- [x] 文件上傳、解析、切塊、向量化
- [x] RAG 問答與引用來源
- [x] SSE 串流回應
- [x] 多輪對話記憶存 MySQL（重啟不遺失），模型呼叫成功後才寫入，失敗不污染對話
- [x] 文件紀錄存 MySQL，片段以 documentId 對應
- [x] 查無資料時不回傳來源
- [x] AI 服務錯誤轉為明確錯誤碼（502 / 503），串流錯誤以 SSE `event: error` 送出
- [x] 多語言 embedding（bge-m3）、中文斷句切塊、檢索命中率評估腳本
- [x] 追問改寫（query rewriting）與追問檢索評估
- [x] 對話記憶 Redis 快取（write-through、TTL、Redis 失效時降級）與 MySQL 過期清理排程
- [x] 限流、熔斷（Resilience4j）、重試與逾時（Spring AI retry＋HTTP 逾時，以故障注入實測）
- [x] 請求追蹤 ID（X-Request-Id、MDC）、問答日誌溯源與個資遮罩
- [x] Function Calling 工具助理（查詢資料庫、日期計算、呼叫內部 API 檢查服務狀態）
- [ ] 多模型切換與負載平衡（Ollama / OpenAI / 通義千問）
- [x] 相對分數門檻，排除分數遠低於第一名的片段
- [x] rerank（cross-encoder 兩階段檢索），服務無法使用時自動降級
- [x] 混合檢索（中文二字詞關鍵字 + 向量，RRF 合併）與專有名詞保留規則
- [x] 文件更新／刪除時同步向量資料，重複上傳回 409
- [x] 答案忠實度評估與防幻覺問答範本
- [ ] 擴充評估題庫，並以 LLM 自動判斷答案是否出自來源片段
