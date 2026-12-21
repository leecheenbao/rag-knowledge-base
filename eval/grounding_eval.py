"""答案忠實度評估：檢查模型是否只根據知識庫回答，透過問答 API 執行。

題目刻意分成兩類，而且主題都在知識庫內：
- 有答案（expect 為字串）：答案要包含 expect，且不能回答查無資料（避免為了不幻覺而什麼都拒答）。
- 相關但沒答案（expect 為 null）：知識庫有講這個主題，卻沒有回答這個問題，
  例如員工手冊有「遠端工作」一章，但沒寫誰核准。答案必須以「知識庫中沒有相關資料」開頭，
  否則就是模型用常識編造。

history 是同一個對話中先問的題目，用來測追問。

用法：python3 eval/grounding_eval.py [--base-url http://localhost:8081]
"""
import argparse
import json
import pathlib
import urllib.request
import uuid

NO_ANSWER = "知識庫中沒有相關資料"


def ask(base_url, question, conversation_id):
    req = urllib.request.Request(f"{base_url}/api/chat",
                                 data=json.dumps({"question": question, "conversationId": conversation_id}).encode(),
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=300) as resp:
        return json.load(resp)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base-url", default="http://localhost:8081")
    args = ap.parse_args()

    cases = json.loads((pathlib.Path(__file__).parent / "grounding.json").read_text(encoding="utf-8"))
    answered = answerable = refused = unanswerable = 0
    for c in cases:
        cid = "ground-" + uuid.uuid4().hex[:8]
        for h in c["history"]:
            ask(args.base_url, h, cid)
        result = ask(args.base_url, c["question"], cid)
        answer = result["answer"].strip()
        is_refusal = answer.startswith(NO_ANSWER)
        if c["expect"] is None:
            unanswerable += 1
            ok = is_refusal
            refused += ok
        else:
            answerable += 1
            ok = not is_refusal and c["expect"] in answer
            answered += ok
        prefix = " → ".join(c["history"] + [c["question"]])
        print(f"{'✅' if ok else '❌'} {prefix}")
        print(f"     檢索：{result['retrievalQuery']}")
        print(f"     答：{answer[:70]}")

    print(f"\n有答案題答對 {answered}/{answerable}，相關但沒答案題正確拒答 {refused}/{unanswerable}")


if __name__ == "__main__":
    main()
