"""檢索品質評估：對知識庫目前的內容，逐題檢查向量檢索能否找到正確片段。

- 有答案的題目（expect 為字串）：通過門檻的前 top-k 個片段中，要有片段包含 expect 文字才算命中。
- 知識庫外的題目（expect 為 null）：不應有任何片段通過門檻，否則算誤撈。

- --max-gap：相對門檻，只保留與第一名分數差距在此範圍內的片段（對應 rag.retrieval.max-gap-from-top）。

用法：python3 eval/retrieval_eval.py [--top-k 4] [--threshold 0.4] [--max-gap 0.1]
需要：Ollama（bge-m3）與 compose 中的 postgres 容器正在執行。
"""
import argparse
import json
import pathlib
import subprocess
import urllib.request

OLLAMA = "http://localhost:11434/api/embed"
MODEL = "bge-m3"
PG = ["docker", "exec", "-i", "rag-knowledge-base-postgres-1", "psql", "-U", "rag", "-d", "rag", "-tA", "-F", "\t"]


def embed(text):
    req = urllib.request.Request(OLLAMA, data=json.dumps({"model": MODEL, "input": text}).encode(),
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req) as resp:
        return json.load(resp)["embeddings"][0]


def search(vector, top_k):
    sql = (f"select 1 - (embedding <=> '{vector}'), replace(content, E'\\n', ' ') "
           f"from vector_store order by embedding <=> '{vector}' limit {top_k};")
    out = subprocess.run(PG, input=sql, capture_output=True, text=True, check=True).stdout
    return [(float(s), c) for s, c in (line.split("\t", 1) for line in out.splitlines() if line)]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--top-k", type=int, default=4)
    ap.add_argument("--threshold", type=float, default=0.4)
    ap.add_argument("--max-gap", type=float, default=None)
    args = ap.parse_args()

    questions = json.loads((pathlib.Path(__file__).parent / "questions.json").read_text(encoding="utf-8"))
    stats = subprocess.run(PG, input="select count(*), round(avg(length(content))), min(length(content)), max(length(content)) from vector_store;",
                           capture_output=True, text=True, check=True).stdout.strip().split("\t")
    print(f"片段數 {stats[0]}，平均 {stats[1]} 字，最短 {stats[2]}，最長 {stats[3]}")

    hits = answerable = clean = unanswerable = 0
    for q in questions:
        results = [(s, c) for s, c in search(embed(q["question"]), args.top_k) if s >= args.threshold]
        if args.max_gap is not None and results:
            top = max(s for s, _ in results)
            results = [(s, c) for s, c in results if s >= top - args.max_gap]
        best = max((s for s, _ in results), default=0)
        if q["expect"] is None:
            unanswerable += 1
            ok = not results
            clean += ok
            note = "無片段通過門檻" if ok else f"誤撈 {len(results)} 塊（最高 {best:.3f}）"
        else:
            answerable += 1
            match = next((s for s, c in results if q["expect"] in c), None)
            ok = match is not None
            hits += ok
            note = f"命中 {match:.3f}" if ok else f"未命中（通過門檻 {len(results)} 塊）"
        print(f"{'✅' if ok else '❌'} {q['question']}  {note}")

    print(f"\n有答案題命中率 {hits}/{answerable}，知識庫外題正確拒答 {clean}/{unanswerable}")


if __name__ == "__main__":
    main()
