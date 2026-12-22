#!/usr/bin/env python3
"""성능 측정 계획 9번: 메모 초안 요청이 한꺼번에 몰릴 때 (docs/perf-plan.md, Issue #74).

초안 요청 N개를 한 순간에 보낸다. 스레드 N개가 모두 준비된 뒤 함께 출발한다(Barrier).
그동안 다른 스레드 4개가 덱 조회(GET /api/p/{shareToken})를 0.05초 간격으로 계속 보낸다.
  - 가짜 LLM이 받은 호출 수와 동시에 처리한 수의 최댓값
  - 초안 요청의 결과(201, 503 QUEUE_FULL 등)별 개수와 응답 시간
  - 초안을 만드는 동안 덱 조회의 p50, p95, 최대, 1초 넘게 걸린 횟수. 부하가 없을 때의 값과 나란히 적는다
같은 일을 되풀이해(기본 3번) 한 줄씩 적는다. 파이썬 표준 라이브러리만 쓴다.

  python3 perf/draft-load/burst.py [--drafts 20] [--runs 3] [--delay-ms 3000] [--base ...] [--fake ...]
"""
import argparse
import collections
import json
import threading
import time
import urllib.error
import urllib.request

MEMO = "3분기 매출은 작년 같은 분기보다 42% 늘었다. 새 고객이 늘었고, 다음 분기에는 재구매에 집중한다."
READERS = 4
READ_INTERVAL = 0.05


def call(method, url, payload=None, timeout=60):
    """(HTTP 상태, 본문 JSON)을 돌려준다. 4xx·5xx도 예외가 아니라 값으로 준다."""
    body = None if payload is None else json.dumps(payload).encode()
    request = urllib.request.Request(url, data=body, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, json.loads(response.read() or b"{}")
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read() or b"{}")


def percentile(values, percent):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(len(ordered) * percent / 100))]


def read_decks(base, share_token, stop, latencies, failures):
    while not stop.is_set():
        begin = time.monotonic()
        try:
            status, _ = call("GET", f"{base}/api/p/{share_token}", timeout=60)
        except Exception:  # 시간 초과, 연결 실패
            status = 0
        latencies.append(time.monotonic() - begin)
        if status != 200:
            failures.append(status)
        time.sleep(READ_INTERVAL)


def with_readers(base, share_token, work):
    """덱 조회를 계속 보내면서 work()를 한다. 조회의 응답 시간 목록과 실패 수를 돌려준다."""
    stop, latencies, failures = threading.Event(), [], []
    readers = [threading.Thread(target=read_decks, args=(base, share_token, stop, latencies, failures))
               for _ in range(READERS)]
    for reader in readers:
        reader.start()
    try:
        work()
    finally:
        stop.set()
        for reader in readers:
            reader.join()
    return latencies, failures


def burst(base, fake, share_token, drafts):
    call("POST", fake + "/reset", {})
    start = threading.Barrier(drafts)
    results = []  # (결과 이름, 걸린 시간)

    def one():
        start.wait()
        begin = time.monotonic()
        try:
            status, body = call("POST", base + "/api/decks/draft", {"memo": MEMO})
            name = "201" if status == 201 else f"{status} {body.get('code', '')}".strip()
        except Exception as error:  # 시간 초과, 연결 실패
            name = type(error).__name__
        results.append((name, time.monotonic() - begin))

    def all_drafts():
        threads = [threading.Thread(target=one) for _ in range(drafts)]
        for thread in threads:
            thread.start()
        for thread in threads:
            thread.join()

    begin = time.monotonic()
    reads, read_failures = with_readers(base, share_token, all_drafts)
    took = time.monotonic() - begin
    by_result = collections.defaultdict(list)
    for name, seconds in results:
        by_result[name].append(seconds)
    return {"took": took, "by_result": by_result, "reads": reads, "read_failures": len(read_failures),
            "llm": call("GET", fake + "/stats")[1]}


def ms(seconds):
    return f"{seconds * 1000:,.0f}ms"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--fake", default="http://localhost:8090")
    parser.add_argument("--drafts", type=int, default=20)
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--delay-ms", type=int, default=3000, help="가짜 LLM이 답하기까지의 시간")
    args = parser.parse_args()
    call("POST", args.fake + "/config", {"delay_ms": args.delay_ms, "output": "valid"})

    status, deck = call("POST", args.base + "/api/decks", {"title": "측정", "coverTitle": "측정"})
    assert status == 201, f"덱을 만들지 못함: {status}"
    share_token = deck["shareToken"]

    # 예열: 초안 하나를 끝까지 만든다(JIT, 커넥션 풀, LLM 연결).
    call("POST", args.base + "/api/decks/draft", {"memo": MEMO})

    quiet, quiet_failures = with_readers(args.base, share_token, lambda: time.sleep(5))
    print(f"부하 없음: 덱 조회 {len(quiet)}번, p50 {ms(percentile(quiet, 50))}, p95 {ms(percentile(quiet, 95))}, "
          f"최대 {ms(max(quiet))}, 실패 {len(quiet_failures)}")

    for run in range(1, args.runs + 1):
        result = burst(args.base, args.fake, share_token, args.drafts)
        print(f"[{run}] 초안 {args.drafts}개 동시, 모두 끝나기까지 {result['took']:.1f}초")
        print(f"    가짜 LLM: 호출 {result['llm']['calls']}번, 동시에 처리한 최댓값 {result['llm']['max_in_flight']}")
        for name, seconds in sorted(result["by_result"].items()):
            print(f"    {name}: {len(seconds)}개, p50 {ms(percentile(seconds, 50))}, 최대 {ms(max(seconds))}")
        reads = result["reads"]
        print(f"    그동안 덱 조회 {len(reads)}번, p50 {ms(percentile(reads, 50))}, p95 {ms(percentile(reads, 95))}, "
              f"최대 {ms(max(reads))}, 1초 넘은 것 {sum(1 for seconds in reads if seconds > 1)}번, "
              f"실패 {result['read_failures']}")
        time.sleep(2)
    call("POST", args.fake + "/config", {"delay_ms": 3000, "output": "valid"})


if __name__ == "__main__":
    main()
