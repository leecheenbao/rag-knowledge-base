"""追問檢索評估：透過問答 API 先問第一題，再用同一個 conversationId 追問，
檢查追問回傳的 sources 是否只包含預期的來源文件。

- 命中：sources 包含預期文件
- 精準：sources 只有預期文件，沒有混入其他不相關文件

用法：python3 eval/followup_eval.py [--base-url http://localhost:8081]
"""
import argparse
import json
import pathlib
import time
import urllib.request
import uuid


def ask(base_url, question, conversation_id):
    req = urllib.request.Request(f"{base_url}/api/chat",
                                 data=json.dumps({"question": question, "conversationId": conversation_id}).encode(),
                                 headers={"Content-Type": "application/json"})
    start = time.time()
    with urllib.request.urlopen(req, timeout=300) as resp:
        return json.load(resp), time.time() - start


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-url", default="http://localhost:8081")
    args = ap.parse_args()

    cases = json.loads((pathlib.Path(__file__).parent / "followups.json").read_text(encoding="utf-8"))
    hits = exact = 0
    total_latency = 0.0
    for c in cases:
        cid = "eval-" + uuid.uuid4().hex[:8]
        ask(args.base_url, c["first"], cid)
        result, latency = ask(args.base_url, c["followup"], cid)
        total_latency += latency
        sources = result["sources"]
        hit = c["expect_source"] in sources
        is_exact = sources == [c["expect_source"]]
        hits += hit
        exact += is_exact
        mark = "✅" if is_exact else ("⚠️" if hit else "❌")
        print(f"{mark} {c['first']} → {c['followup']}")
        print(f"     sources={sources}  {latency:.1f}s")
        print(f"     答：{result['answer'][:60]}")

    n = len(cases)
    print(f"\n命中 {hits}/{n}，精準（只有預期來源）{exact}/{n}，追問平均耗時 {total_latency / n:.1f}s")


if __name__ == "__main__":
    main()
