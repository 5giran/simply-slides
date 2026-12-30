#!/usr/bin/env python3
"""DB가 멈췄을 때 요청이 얼마나 기다리는지 잰다(perf/db-outage/README.md).

  single   DB를 멈춘 뒤 공유 덱 조회(GET /api/p/{shareToken})를 하나씩 5번
  burst    DB를 멈춘 뒤 공유 덱 조회 300개를 한꺼번에. 그동안 홈(GET /)을 0.1초마다 부른다. 3번
  inflight 조회가 쉬지 않고 흐르는 도중에 DB를 멈춘다(방금 쓴 커넥션이 있는 상태). 1번

상태는 normal(DB 정상), stop(docker compose stop), pause(docker compose pause)다.
회차마다 DB를 되살리고, 공유 덱 조회가 3번 연속 200인 것을 확인한 뒤 다음으로 넘어간다.
파이썬 표준 라이브러리만 쓴다.

  python3 perf/db-outage/measure.py --label before
"""
import argparse
import collections
import http.client
import json
import math
import pathlib
import resource
import statistics
import subprocess
import threading
import time
import urllib.parse

HERE = pathlib.Path(__file__).resolve().parent
PROJECT = "simply-slides-drill"  # 이 프로젝트의 컨테이너만 멈춘다. 평소 쓰는 스택을 건드리지 않게 고정했다.
CLIENT_TIMEOUT = 120  # 클라이언트가 포기하는 시간(초). 서버에 상한이 없으면 여기서 끊긴다(TIMEOUT으로 적는다).
BURST = 300
HOME_INTERVAL = 0.1
HOME_MIN_WINDOW = 3.0  # 몰림이 금방 끝나도 홈을 적어도 이만큼은 부른다(표본이 몇 개뿐이지 않게)


def call(base, method, path, body=None, headers=None):
    """(결과, 걸린 초, 응답 헤더, 본문). 결과는 상태 코드이거나 TIMEOUT, 예외 이름이다."""
    url = urllib.parse.urlsplit(base)
    connection = http.client.HTTPConnection(url.hostname, url.port, timeout=CLIENT_TIMEOUT)
    begin = time.monotonic()
    try:
        connection.request(method, path, body, headers or {})
        response = connection.getresponse()
        data = response.read()
        return response.status, time.monotonic() - begin, dict(response.getheaders()), data
    except TimeoutError:
        return "TIMEOUT", time.monotonic() - begin, {}, b""
    except (OSError, http.client.HTTPException) as error:
        return type(error).__name__, time.monotonic() - begin, {}, b""
    finally:
        connection.close()


def compose(*args):
    subprocess.run(["docker", "compose", "-p", PROJECT, *args], check=True, capture_output=True, text=True)


def break_db(state):
    if state != "normal":
        compose(state, "mysql")


def restore_db(state):
    if state != "normal":
        compose({"stop": "start", "pause": "unpause"}[state], "mysql")


def wait_healthy(base, deck_path, limit=180):
    """공유 덱 조회가 3번 연속 200이고, 홈도 200일 때까지 기다린다."""
    begin, streak = time.monotonic(), 0
    while streak < 3:
        if time.monotonic() - begin > limit:
            raise SystemExit("DB를 되살렸는데 덱 조회가 돌아오지 않는다")
        streak = streak + 1 if call(base, "GET", deck_path)[0] == 200 else 0
        time.sleep(0.2)
    assert call(base, "GET", "/")[0] == 200
    return time.monotonic() - begin


def warm_up(base, deck_path):
    """몰림과 같은 부하를 한 번 보내 JIT과 커넥션 풀을 데운 뒤, 풀이 조용해지게 잠깐 쉰다."""
    fire_together(base, deck_path, 100)
    time.sleep(2)


def percentile(values, p):
    return sorted(values)[max(0, math.ceil(len(values) * p) - 1)]


def summary(samples):
    times = [seconds for _, seconds in samples]
    return {"count": len(samples), "results": dict(collections.Counter(str(result) for result, _ in samples)),
            "p50": round(percentile(times, 0.5), 3), "p95": round(percentile(times, 0.95), 3), "max": round(max(times), 3)}


def fire_together(base, path, count):
    samples, barrier = [], threading.Barrier(count)

    def one():
        barrier.wait()
        samples.append(call(base, "GET", path)[:2])

    threads = [threading.Thread(target=one) for _ in range(count)]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    return samples


class HomeProbe:
    """홈을 시작 시각 기준 0.1초마다 부른다. 앞 요청이 안 끝나도 다음을 보낸다(느린 구간의 표본이 줄지 않게)."""

    def __init__(self, base):
        self.base, self.samples, self.threads, self.stop = base, [], [], threading.Event()
        self.thread = threading.Thread(target=self.run)

    def run(self):
        begin, number = time.monotonic(), 0
        while not (self.stop.is_set() and time.monotonic() - begin >= HOME_MIN_WINDOW):
            thread = threading.Thread(target=lambda: self.samples.append(call(self.base, "GET", "/")[:2]))
            thread.start()
            self.threads.append(thread)
            number += 1
            time.sleep(max(0, begin + number * HOME_INTERVAL - time.monotonic()))

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.stop.set()
        self.thread.join()
        for thread in self.threads:
            thread.join()


def single(base, deck_path, state):
    warm_up(base, deck_path)
    break_db(state)
    try:
        return [[result, round(seconds, 3)] for result, seconds in (call(base, "GET", deck_path)[:2] for _ in range(5))]
    finally:
        restore_db(state)
        wait_healthy(base, deck_path)


def burst(base, deck_path, state):
    warm_up(base, deck_path)
    break_db(state)
    try:
        with HomeProbe(base) as home:
            decks = fire_together(base, deck_path, BURST)
        return {"deck": summary(decks), "home": summary(home.samples)}
    finally:
        restore_db(state)
        wait_healthy(base, deck_path)


def inflight(base, deck_path, state):
    """스레드 10개가 조회를 되풀이하는 도중에 DB를 멈춘다. 멈춘 뒤에 끝났거나 실패한 요청들이 얼마나 걸렸는지 본다."""
    warm_up(base, deck_path)
    stopping, samples = threading.Event(), []

    def loop():
        while True:
            broken_before = stopping.is_set()
            sample = call(base, "GET", deck_path)[:2]
            # 멈추는 명령이 도는 사이(약 1초)에 실패한 요청도 센다.
            if stopping.is_set() or sample[0] != 200:
                samples.append(sample)
            if broken_before or sample[0] != 200:
                return

    threads = [threading.Thread(target=loop) for _ in range(10)]
    for thread in threads:
        thread.start()
    time.sleep(1)
    try:
        break_db(state)
        stopping.set()
        for thread in threads:
            thread.join()
        return summary(samples)
    finally:
        restore_db(state)
        wait_healthy(base, deck_path)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default="http://127.0.0.1:18080")
    parser.add_argument("--label", required=True, help="결과 파일 이름(before, after)")
    parser.add_argument("--states", nargs="+", default=["normal", "stop", "pause"], choices=["normal", "stop", "pause"])
    parser.add_argument("--modes", nargs="+", default=["single", "burst", "inflight"], choices=["single", "burst", "inflight"])
    parser.add_argument("--rounds", type=int, default=3)
    args = parser.parse_args()
    # 한꺼번에 여는 소켓이 맥의 기본 상한(256)을 넘는다.
    resource.setrlimit(resource.RLIMIT_NOFILE, (4096, resource.getrlimit(resource.RLIMIT_NOFILE)[1]))

    status, _, _, data = call(args.base, "POST", "/api/decks", json.dumps({"title": "DB 중단 측정", "coverTitle": "DB 중단 측정"}),
                              {"Content-Type": "application/json"})
    assert status == 201, (status, data)
    deck_path = "/api/p/" + json.loads(data)["shareToken"]
    wait_healthy(args.base, deck_path)

    path = HERE / "results" / f"{args.label}.json"
    path.parent.mkdir(exist_ok=True)
    output = {"startedAt": time.strftime("%Y-%m-%d %H:%M:%S"), "burst": BURST, "clientTimeout": CLIENT_TIMEOUT, "states": {}}

    def record(state, mode, value):
        # 회차마다 바로 저장한다. 도중에 멈춰도 잰 값이 남는다.
        output["states"].setdefault(state, {}).setdefault(mode, []).append(value)
        path.write_text(json.dumps(output, ensure_ascii=False, indent=2) + "\n")
        print(time.strftime("%H:%M:%S"), state, mode, json.dumps(value, ensure_ascii=False), flush=True)

    for state in args.states:
        if "single" in args.modes:
            record(state, "single", single(args.base, deck_path, state))
        if "burst" in args.modes:
            for _ in range(args.rounds):
                record(state, "burst", burst(args.base, deck_path, state))
            rounds = output["states"][state]["burst"]
            for target in ("deck", "home"):
                middle = {key: statistics.median(r[target][key] for r in rounds) for key in ("p50", "p95", "max")}
                print(f"  {state} {target} 중앙값: {middle}", flush=True)
        if "inflight" in args.modes and state != "normal":
            record(state, "inflight", inflight(args.base, deck_path, state))


if __name__ == "__main__":
    main()
