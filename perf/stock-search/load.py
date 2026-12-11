#!/usr/bin/env python3
"""성능 측정 계획 7번: 소재 검색 캐시 (docs/perf-plan.md).

동시 사용자 30명이 2분 동안 검색한다. 검색어는 50개이고 자주 쓰는 10개가 요청의 70%다.
사용자 한 명은 "검색 → 응답 → 1초 쉼"을 되풀이한다(사람이 결과를 보는 시간).
  - 응답 시간 p50, p95
  - 가짜 Pixabay가 받은 호출 수, 캐시 적중률(1 - 호출 수 / 요청 수)
한 번 예열한 뒤 3번 재고 중앙값을 낸다. 매번 Redis를 비우고 시작한다(캐시가 빈 상태에서 출발).
파이썬 표준 라이브러리만 쓴다.

  python3 perf/stock-search/load.py [--base http://localhost:8080] [--fake http://localhost:8089] [--project simply-slides]
"""
import argparse
import json
import random
import statistics
import subprocess
import threading
import time
import urllib.parse
import urllib.request

# 자주 쓰는 10개(요청의 70%)와 나머지 40개. 한글과 영어를 섞었다.
POPULAR = ["회의", "팀", "성장", "office", "business", "team", "nature", "city", "데이터", "커피"]
OTHERS = ["산", "바다", "하늘", "숲", "도시 야경", "노트북", "책상", "악수", "그래프", "지도",
          "mountain", "ocean", "sky", "forest", "skyline", "laptop", "desk", "handshake", "chart", "map",
          "아이디어", "전구", "로켓", "목표", "계단", "다리", "길", "문", "창문", "시계",
          "idea", "light bulb", "rocket", "target", "stairs", "bridge", "road", "door", "window", "clock"]
POPULAR_SHARE = 0.7


def call(method, url, token=None, body=None, timeout=10):
    request = urllib.request.Request(url, data=body, method=method,
                                     headers={"Content-Type": "application/json"} if body else {})
    if token:
        request.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, json.loads(response.read() or b"null")


def user(base, token, seed, until, think, latencies, failures):
    """사용자 한 명. 끝날 시각까지 검색하고 쉬기를 되풀이한다."""
    rng = random.Random(seed)
    mine = []
    while time.monotonic() < until:
        query = rng.choice(POPULAR) if rng.random() < POPULAR_SHARE else rng.choice(OTHERS)
        url = f"{base}/api/stock-photos?query={urllib.parse.quote(query)}&page=1"
        begin = time.monotonic()
        try:
            _, result = call("GET", url, token)
            ok = result["available"] and len(result["photos"]) == 20
        except Exception:  # 시간 초과, 연결 실패, 4xx·5xx
            ok = False
        mine.append(time.monotonic() - begin)
        if not ok:
            failures.append(query)
        time.sleep(think)
    latencies.extend(mine)


def percentile(values, percent):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(len(ordered) * percent / 100))]


def run(base, fake, token, users, duration, think, seed):
    call("POST", fake + "/reset", body=b"{}")
    latencies, failures = [], []
    until = time.monotonic() + duration
    threads = [threading.Thread(target=user, args=(base, token, seed * 1000 + i, until, think, latencies, failures))
               for i in range(users)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    calls = call("GET", fake + "/calls")[1]["calls"]
    requests = len(latencies)
    return {
        "requests": requests,
        "failures": len(failures),
        "p50_ms": percentile(latencies, 50) * 1000,
        "p95_ms": percentile(latencies, 95) * 1000,
        "pixabay_calls": calls,
        "hit_rate": 1 - calls / requests,
    }


def flush_redis(project):
    """캐시를 비운다(요청 횟수 카운터도 함께 지워진다)."""
    subprocess.run(["docker", "compose", "-p", project, "exec", "-T", "redis", "redis-cli", "FLUSHALL"],
                   check=True, capture_output=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--fake", default="http://localhost:8089")
    parser.add_argument("--project", default="simply-slides")
    parser.add_argument("--users", type=int, default=30)
    parser.add_argument("--duration", type=int, default=120)
    parser.add_argument("--think", type=float, default=1.0)
    parser.add_argument("--runs", type=int, default=3)
    args = parser.parse_args()

    _, deck = call("POST", args.base + "/api/decks", body=json.dumps({"title": "측정", "coverTitle": "검색 측정"}).encode())
    token = deck["editToken"]

    print("예열 15초 (JIT, 커넥션 풀)")
    run(args.base, args.fake, token, args.users, 15, args.think, seed=0)

    results = []
    for number in range(1, args.runs + 1):
        flush_redis(args.project)
        result = run(args.base, args.fake, token, args.users, args.duration, args.think, seed=number)
        results.append(result)
        print(f"{number}회: 요청 {result['requests']}, 실패 {result['failures']}, p50 {result['p50_ms']:.0f}ms, "
              f"p95 {result['p95_ms']:.0f}ms, Pixabay 호출 {result['pixabay_calls']}, 적중률 {result['hit_rate']:.1%}")

    def median(key):
        return statistics.median(result[key] for result in results)

    print(f"중앙값: 요청 {median('requests'):.0f}, p50 {median('p50_ms'):.0f}ms, p95 {median('p95_ms'):.0f}ms, "
          f"Pixabay 호출 {median('pixabay_calls'):.0f}, 적중률 {median('hit_rate'):.1%}")
    per_minute = median("pixabay_calls") / (args.duration / 60)
    print(f"Pixabay 호출: 1분에 {per_minute:.0f}회 (실제 한도는 API 키 하나에 1분 100회)")


if __name__ == "__main__":
    main()
