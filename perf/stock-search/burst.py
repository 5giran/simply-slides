#!/usr/bin/env python3
"""성능 측정 계획 7번의 확장: 캐시가 빈 상태에서 같은 검색어가 한꺼번에 몰릴 때 (docs/perf-plan.md, Issue #18).

같은 검색어 요청 N개(기본 50)를 한 순간에 보낸다. 스레드 N개가 모두 준비된 뒤 함께 출발한다(Barrier).
  - 가짜 Pixabay가 받은 호출 수: 합치지 않으면 N에 가깝고, 합치면 1이어야 한다
  - 응답 시간 p50, p95, 최대
매번 Redis를 비우고(캐시가 빈 상태) 같은 일을 되풀이해 중앙값을 낸다. 파이썬 표준 라이브러리만 쓴다.

  python3 perf/stock-search/burst.py [--concurrency 50] [--runs 5] [--base ...] [--fake ...] [--project ...]
"""
import argparse
import json
import statistics
import sys
import threading
import time
import urllib.parse

# 같은 폴더의 load.py를 불러 쓴다. 저장소에 __pycache__를 남기지 않는다.
sys.dont_write_bytecode = True
from load import call, flush_redis, percentile  # noqa: E402

QUERY = "회의"


def burst(base, fake, token, concurrency, query):
    call("POST", fake + "/reset", body=b"{}")
    url = f"{base}/api/stock-photos?query={urllib.parse.quote(query)}&page=1"
    start = threading.Barrier(concurrency)
    latencies, failures = [], []

    def one():
        start.wait()
        begin = time.monotonic()
        try:
            _, result = call("GET", url, token)
            ok = result["available"] and len(result["photos"]) == 20
        except Exception:  # 시간 초과, 연결 실패, 4xx·5xx
            ok = False
        latencies.append(time.monotonic() - begin)
        if not ok:
            failures.append(query)

    threads = [threading.Thread(target=one) for _ in range(concurrency)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    return {
        "failures": len(failures),
        "pixabay_calls": call("GET", fake + "/calls")[1]["calls"],
        "p50_ms": percentile(latencies, 50) * 1000,
        "p95_ms": percentile(latencies, 95) * 1000,
        "max_ms": max(latencies) * 1000,
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--fake", default="http://localhost:8089")
    parser.add_argument("--project", default="simply-slides")
    parser.add_argument("--concurrency", type=int, default=50)
    parser.add_argument("--runs", type=int, default=5)
    args = parser.parse_args()

    _, deck = call("POST", args.base + "/api/decks", body=json.dumps({"title": "측정", "coverTitle": "몰림 측정"}).encode())
    token = deck["editToken"]

    # 예열: JIT와 커넥션 풀. 다른 검색어로 몰림을 몇 번 보낸 뒤 캐시를 비운다.
    print("예열 (다른 검색어로 몰림 5번)")
    for number in range(5):
        burst(args.base, args.fake, token, args.concurrency, f"warmup-{number}")

    results = []
    for number in range(1, args.runs + 1):
        flush_redis(args.project)
        result = burst(args.base, args.fake, token, args.concurrency, QUERY)
        results.append(result)
        print(f"{number}회: 동시 {args.concurrency}개, 실패 {result['failures']}, Pixabay 호출 {result['pixabay_calls']}, "
              f"p50 {result['p50_ms']:.0f}ms, p95 {result['p95_ms']:.0f}ms, 최대 {result['max_ms']:.0f}ms")

    def median(key):
        return statistics.median(result[key] for result in results)

    print(f"중앙값: Pixabay 호출 {median('pixabay_calls'):.0f} (최소 {min(r['pixabay_calls'] for r in results)}, "
          f"최대 {max(r['pixabay_calls'] for r in results)}), p50 {median('p50_ms'):.0f}ms, "
          f"p95 {median('p95_ms'):.0f}ms, 최대 {median('max_ms'):.0f}ms")


if __name__ == "__main__":
    main()
