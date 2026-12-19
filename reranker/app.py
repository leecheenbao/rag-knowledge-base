"""本機 rerank 服務：以 cross-encoder（BAAI/bge-reranker-v2-m3）為片段重新打分。

API 與 HuggingFace Text Embeddings Inference（TEI）的 /rerank 相容，
Java 端換成 TEI 或其他相容服務時不必改程式。

  POST /rerank {"query": "...", "texts": ["...", "..."]}
  → [{"index": 1, "score": 0.93}, {"index": 0, "score": 0.02}]  依分數由高到低

分數經 sigmoid 落在 0–1，越高越相關。

啟動：
  python3.12 -m venv .venv && .venv/bin/pip install -r requirements.txt
  .venv/bin/uvicorn app:app --port 8082
"""
import os

import torch
from fastapi import FastAPI
from pydantic import BaseModel
from sentence_transformers import CrossEncoder

MODEL = os.environ.get("RERANK_MODEL", "BAAI/bge-reranker-v2-m3")
DEVICE = "mps" if torch.backends.mps.is_available() else "cpu"

# GPU 上用半精度：分數與 fp32 相同，速度約快 25%（M4 實測 9 塊約 2.2 秒）
model = CrossEncoder(MODEL, device=DEVICE, max_length=512,
                     model_kwargs={"dtype": torch.float16} if DEVICE == "mps" else {})
app = FastAPI(title="reranker")


class RerankRequest(BaseModel):
    query: str
    texts: list[str]


class Rank(BaseModel):
    index: int
    score: float


@app.post("/rerank")
def rerank(req: RerankRequest) -> list[Rank]:
    if not req.texts:
        return []
    scores = model.predict([(req.query, t) for t in req.texts])
    ranks = [Rank(index=i, score=float(s)) for i, s in enumerate(scores)]
    return sorted(ranks, key=lambda r: r.score, reverse=True)


@app.get("/health")
def health():
    return {"model": MODEL, "device": DEVICE}
