#!/usr/bin/env python3
"""성능 측정 계획 10번: 글 다듬기와 메모 초안이 함께 쓰는 상한 (docs/perf-plan.md, Issue #71).

다듬기 요청 N개(와 초안 요청 M개)를 한 순간에 보낸다. 스레드가 모두 준비된 뒤 함께 출발한다(Barrier).
그동안 다른 스레드 4개가 덱 조회(GET /api/p/{shareToken})를 0.05초 간격으로 계속 보낸다.
  - 가짜 LLM이 받은 호출 수와 동시에 처리한 수의 최댓값(두 기능을 합친 값)
  - 요청의 결과(다듬기 200, 초안 201, 503 QUEUE_FULL 등)별 개수와 응답 시간
  - 그동안 덱 조회의 p50, p95, 최대, 1초 넘게 걸린 횟수. 부하가 없을 때의 값과 나란히 적는다
같은 일을 되풀이해(기본 3번) 한 줄씩 적는다. 파이썬 표준 라이브러리만 쓴다.

  python3 perf/draft-load/polish_burst.py [--polishes 20] [--drafts 0] [--runs 3] [--delay-ms 3000] [--base ...] [--fake ...]
"""
import argparse
import collections
import json
import sys
import threading
import time
import urllib.error
import urllib.request

sys.dont_write_bytecode = True
from burst import MEMO, call, ms, percentile, with_readers  # noqa: E402

# 다듬을 글(한 문장 레이아웃의 글). 20자 이상 500자 이하이고 문장이 둘이다.
TEXT = "3분기 매출은 작년 같은 분기보다 42% 늘었습니다. 새 고객이 크게 늘었고 다음 분기에는 재구매에 집중하겠습니다."


def send(method, url, token, payload=None, if_match=None, timeout=60):
    """편집 토큰을 붙여 보낸다. (HTTP 상태, 본문 JSON, 응답 헤더)를 돌려준다. 4xx·5xx도 값으로 준다."""
    headers = {"Authorization": f"Bearer {token}"}
    if payload is not None:
        headers["Content-Type"] = "application/json"
    if if_match:
        headers["If-Match"] = if_match
    body = None if payload is None else json.dumps(payload).encode()
    request = urllib.request.Request(url, data=body, method=method, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, json.loads(response.read() or b"{}"), response.headers
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read() or b"{}"), error.headers


def make_slide(base):
    """덱 하나와 다듬을 장(한 문장) 하나를 만든다. (편집 토큰, 공유 토큰, 슬라이드 ID)를 돌려준다."""
    status, deck = call("POST", base + "/api/decks", {"title": "측정", "coverTitle": "측정"})
    assert status == 201, f"덱을 만들지 못함: {status}"
    token = deck["editToken"]
    status, _, headers = send("GET", base + "/api/deck", token)
    assert status == 200, f"덱을 읽지 못함: {status}"
    status, slide, _ = send("POST", base + "/api/deck/slides", token,
                            {"layout": "STATEMENT", "content": {"text": TEXT}, "position": 1}, if_match=headers["ETag"])
    assert status == 201, f"장을 만들지 못함: {status} {slide}"
    return token, deck["shareToken"], slide["id"]


def polish(base, token, slide_id, timeout=60):
    status, body, _ = send("POST", f"{base}/api/deck/slides/{slide_id}/polish", token, timeout=timeout)
    return status, body


def burst(base, fake, token, share_token, slide_id, polishes, drafts):
    call("POST", fake + "/reset", {})
    start = threading.Barrier(polishes + drafts)
    results = []  # (결과 이름, 걸린 시간)

    def one(kind):
        start.wait()
        begin = time.monotonic()
        try:
            if kind == "다듬기":
                status, body = polish(base, token, slide_id)
            else:
                status, body = call("POST", base + "/api/decks/draft", {"memo": MEMO})
            name = f"{kind} {status} {body.get('code', '')}".strip() if status >= 400 else f"{kind} {status}"
        except Exception as error:  # 시간 초과, 연결 실패
            name = f"{kind} {type(error).__name__}"
        results.append((name, time.monotonic() - begin))

    def everything():
        threads = [threading.Thread(target=one, args=(kind,)) for kind in ["다듬기"] * polishes + ["초안"] * drafts]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()

    begin = time.monotonic()
    reads, read_failures = with_readers(base, share_token, everything)
    took = time.monotonic() - begin
    by_result = collections.defaultdict(list)
    for name, seconds in results:
        by_result[name].append(seconds)
    return {"took": took, "by_result": by_result, "reads": reads, "read_failures": len(read_failures),
            "llm": call("GET", fake + "/stats")[1]}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--fake", default="http://localhost:8090")
    parser.add_argument("--polishes", type=int, default=20)
    parser.add_argument("--drafts", type=int, default=0, help="함께 보낼 메모 초안 요청 수")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--delay-ms", type=int, default=3000, help="가짜 LLM이 답하기까지의 시간")
    args = parser.parse_args()
    call("POST", args.fake + "/config", {"delay_ms": args.delay_ms, "output": "valid", "polish": "shorten"})

    token, share_token, slide_id = make_slide(args.base)

    # 예열: 제안 하나를 끝까지 받는다(JIT, 커넥션 풀, LLM 연결).
    status, body = polish(args.base, token, slide_id)
    assert status == 200, f"예열 실패: {status} {body}"

    quiet, quiet_failures = with_readers(args.base, share_token, lambda: time.sleep(5))
    print(f"부하 없음: 덱 조회 {len(quiet)}번, p50 {ms(percentile(quiet, 50))}, p95 {ms(percentile(quiet, 95))}, "
          f"최대 {ms(max(quiet))}, 실패 {len(quiet_failures)}")

    sent = f"다듬기 {args.polishes}개" + (f" + 초안 {args.drafts}개" if args.drafts else "")
    for run in range(1, args.runs + 1):
        result = burst(args.base, args.fake, token, share_token, slide_id, args.polishes, args.drafts)
        print(f"[{run}] {sent} 동시, 모두 끝나기까지 {result['took']:.1f}초")
        print(f"    가짜 LLM: 호출 {result['llm']['calls']}번, 동시에 처리한 최댓값 {result['llm']['max_in_flight']}")
        for name, seconds in sorted(result["by_result"].items()):
            print(f"    {name}: {len(seconds)}개, p50 {ms(percentile(seconds, 50))}, 최대 {ms(max(seconds))}")
        reads = result["reads"]
        print(f"    그동안 덱 조회 {len(reads)}번, p50 {ms(percentile(reads, 50))}, p95 {ms(percentile(reads, 95))}, "
              f"최대 {ms(max(reads))}, 1초 넘은 것 {sum(1 for seconds in reads if seconds > 1)}번, "
              f"실패 {result['read_failures']}")
        time.sleep(2)
    call("POST", args.fake + "/config", {"delay_ms": 3000, "output": "valid", "polish": "shorten"})


if __name__ == "__main__":
    main()
