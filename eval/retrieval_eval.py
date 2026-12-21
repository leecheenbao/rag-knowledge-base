"""檢索品質評估：對知識庫目前的內容，逐題檢查向量檢索能否找到正確片段。

- 有答案的題目（expect 為字串）：通過門檻的前 top-k 個片段中，要有片段包含 expect 文字才算命中。
- 知識庫外的題目（expect 為 null）：不應有任何片段通過門檻，否則算誤撈。

- --max-gap：相對門檻，只保留與第一名分數差距在此範圍內的片段（對應 rag.retrieval.max-gap-from-top）。

- --hybrid：混合檢索，向量與關鍵字（中文二字詞＋英文單字，依 IDF 加權）各撈候選，
  以 RRF 合併成 --candidates 個（對應 rag.hybrid.*，需搭配 --rerank）。
- --rerank：兩階段檢索，先以向量撈 --candidates 個候選，再交給 rerank 服務重新打分，
  取分數達 --min-score 的前 top-k 個（對應 rag.rerank.*）。此時印出的分數是 rerank 分數。

用法：python3 eval/retrieval_eval.py [--top-k 4] [--threshold 0.4] [--max-gap 0.1]
      python3 eval/retrieval_eval.py --rerank [--candidates 10] [--min-score 0.02] [--hybrid]
需要：Ollama（bge-m3）與 compose 中的 postgres 容器正在執行；--rerank 另需 reranker/app.py。
"""
import argparse
import json
import pathlib
import re
import subprocess
import urllib.request

OLLAMA = "http://localhost:11434/api/embed"
RERANK = "http://localhost:8082/rerank"
MODEL = "bge-m3"
PG = ["docker", "exec", "-i", "rag-knowledge-base-postgres-1", "psql", "-U", "rag", "-d", "rag", "-tA", "-F", "\t"]


def embed(text):
    req = urllib.request.Request(OLLAMA, data=json.dumps({"model": MODEL, "input": text}).encode(),
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req) as resp:
        return json.load(resp)["embeddings"][0]


def rerank(query, results):
    req = urllib.request.Request(RERANK, data=json.dumps({"query": query, "texts": [c for _, c in results]}).encode(),
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req) as resp:
        return [(r["score"], results[r["index"]][1]) for r in json.load(resp)]


def keyword_terms(text):
    """中文切成二字詞（同 Lucene CJKAnalyzer），英文與數字保留整個單字；與 KeywordSearch.java 一致。"""
    terms = {w.lower() for w in re.findall(r"[A-Za-z0-9][A-Za-z0-9.+#-]*", text) if len(w) >= 2}
    for run in re.findall(r"[\u4e00-\u9fff]{2,}", text):
        terms.update(run[i:i + 2] for i in range(len(run) - 1))
    return sorted(terms)


def keyword_search(query, top_k):
    terms = keyword_terms(query)
    if not terms:
        return []
    arr = "ARRAY[" + ",".join("'" + t.replace("'", "''") + "'" for t in terms) + "]::text[]"
    sql = (f"with terms(t) as (select unnest({arr})), n as (select count(*)::float n from vector_store), "
           "df as (select t, count(v.id)::float df from terms left join vector_store v on v.content ilike '%' || t || '%' group by t) "
           "select sum(ln(1 + (n.n - df.df + 0.5) / (df.df + 0.5))), replace(v.content, E'\n', ' ') "
           "from vector_store v join df on df.df > 0 and v.content ilike '%' || df.t || '%' cross join n "
           f"group by v.id, v.content order by 1 desc limit {top_k};")
    out = subprocess.run(PG, input=sql, capture_output=True, text=True, check=True).stdout
    return [(float(s), c) for s, c in (line.split("\t", 1) for line in out.splitlines() if line)]


def rare_ascii_terms(query, min_idf=1.0):
    """問題中的英文專有名詞／代碼，且只出現在少數片段（IDF ≥ min_idf）；與 KeywordSearch.java 一致。"""
    words = [w for w in keyword_terms(query) if w.isascii()]
    if not words:
        return []
    arr = "ARRAY[" + ",".join("'" + w.replace("'", "''") + "'" for w in words) + "]::text[]"
    sql = (f"with terms(t) as (select unnest({arr})), n as (select count(*)::float n from vector_store) "
           "select t from terms cross join n left join vector_store v on v.content ilike '%' || t || '%' "
           f"group by t, n.n having count(v.id) > 0 and ln(1 + (n.n - count(v.id) + 0.5) / (count(v.id) + 0.5)) >= {min_idf};")
    out = subprocess.run(PG, input=sql, capture_output=True, text=True, check=True).stdout
    return [l for l in out.splitlines() if l]


def rrf(*ranked_lists, k=60):
    """Reciprocal Rank Fusion：只看名次不看分數，向量分數與關鍵字分數尺度不同也能合併。"""
    scores, texts = {}, {}
    for ranked in ranked_lists:
        for rank, (_, c) in enumerate(ranked, start=1):
            scores[c] = scores.get(c, 0) + 1 / (k + rank)
            texts[c] = c
    return [(s, c) for c, s in sorted(scores.items(), key=lambda x: -x[1])]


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
    ap.add_argument("--rerank", action="store_true")
    ap.add_argument("--hybrid", action="store_true")
    ap.add_argument("--candidates", type=int, default=10)
    ap.add_argument("--min-score", type=float, default=0.02)
    args = ap.parse_args()

    questions = json.loads((pathlib.Path(__file__).parent / "questions.json").read_text(encoding="utf-8"))
    stats = subprocess.run(PG, input="select count(*), round(avg(length(content))), min(length(content)), max(length(content)) from vector_store;",
                           capture_output=True, text=True, check=True).stdout.strip().split("\t")
    print(f"片段數 {stats[0]}，平均 {stats[1]} 字，最短 {stats[2]}，最長 {stats[3]}")

    hits = answerable = clean = unanswerable = 0
    for q in questions:
        fetch = max(args.candidates, args.top_k) if args.rerank else args.top_k
        results = [(s, c) for s, c in search(embed(q["question"]), fetch) if s >= args.threshold]
        if args.hybrid:
            results = rrf(results, keyword_search(q["question"], fetch))[:fetch]
        if args.rerank and results:
            ranked = rerank(q["question"], results)
            best_rerank = ranked[0][0]
            exact = rare_ascii_terms(q["question"]) if args.hybrid else []
            results = [(s, c) for s, c in ranked
                       if s >= args.min_score or any(w in c.lower() for w in exact)][:args.top_k]
            if q["expect"] is None and not results:
                print(f"   （{q['question']} rerank 最高 {best_rerank:.3f}）")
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
