#!/usr/bin/env python3
"""성능 측정 계획 8번: PDF 생성 (docs/perf-plan.md).

슬라이드 30장(사진 20장 포함) 덱을 여러 개 만들어 두고 잰다.
  1. PDF 한 개: 요청부터 READY까지 걸린 시간, 그동안 Gotenberg 컨테이너의 최대 메모리
  2. 같은 버전 재요청(이미 만든 PDF): 응답 시간
  3. 서로 다른 덱의 PDF 요청 N개를 한꺼번에: 받은 수(202)와 거절된 수(503), 받은 것이 모두 끝나는 시간,
     거절된 것까지 Retry-After를 지켜 다시 보내 모두 끝나는 시간, 그동안 덱 조회(GET /api/deck)의 응답 시간
파이썬 표준 라이브러리만 쓴다.

  python3 perf/pdf-load/load.py <사진 폴더> [--base http://localhost:8080] [--decks 10] [--project simply-slides]
"""
import argparse
import concurrent.futures
import json
import pathlib
import subprocess
import threading
import time
import urllib.error
import urllib.request

SLIDES = 30  # 앞표지 + 사진 20장 + 한 문장 8장 + 뒷표지


def call(method, url, token=None, body=None, headers=None, timeout=10):
    request = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    if token:
        request.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, response.headers, response.read()


def send_json(method, base, path, token, payload=None, headers=None):
    body = json.dumps(payload).encode() if payload is not None else None
    status, response_headers, data = call(method, base + path, token, body,
                                          {"Content-Type": "application/json", **(headers or {})})
    return status, response_headers, json.loads(data) if data else None


def make_deck(base, photos, number):
    """덱 하나: 사진 20장을 올려 처리가 끝나길 기다린 뒤, 사진 꽉 20장과 한 문장 8장을 넣는다."""
    _, _, deck = send_json("POST", base, "/api/decks", None, {"title": f"측정 {number}", "coverTitle": f"측정용 덱 {number}"})
    token = deck["editToken"]
    image_ids = []
    for path in photos:
        data = path.read_bytes()
        _, _, upload = send_json("POST", base, "/api/deck/images/uploads", token, {"contentType": "image/jpeg", "size": len(data)})
        call("PUT", upload["uploadUrl"], body=data, headers={"Content-Type": "image/jpeg"}, timeout=60)
        while True:  # 처리 대기열이 차 있으면(503) 잠시 뒤에 다시 알린다
            try:
                call("POST", f"{base}/api/deck/images/{upload['id']}/complete", token)
                break
            except urllib.error.HTTPError as error:
                if error.code != 503:
                    raise
                time.sleep(int(error.headers.get("Retry-After", "5")))
        image_ids.append(upload["id"])
    while True:
        images = json.loads(call("GET", base + "/api/deck/images", token)[2])
        if all(image["status"] in ("READY", "FAILED") for image in images):
            break
        time.sleep(0.5)
    assert all(image["status"] == "READY" for image in images), "처리에 실패한 사진이 있다"

    etag = call("GET", base + "/api/deck", token)[1]["ETag"]
    for i in range(SLIDES - 2):
        if i < len(image_ids):
            slide = {"layout": "FULL_PHOTO", "content": {"image": {"imageId": image_ids[i]}, "caption": f"사진 {i + 1}"}}
        else:
            slide = {"layout": "STATEMENT", "content": {"text": f"한 장에 하나의 강조 {i + 1}"}}
        _, response_headers, _ = send_json("POST", base, "/api/deck/slides", token, slide, {"If-Match": etag})
        etag = response_headers["ETag"]
    return token


def request_pdf(base, token):
    """PDF를 요청한다. (상태 코드, 응답 본문, Retry-After 초)"""
    try:
        status, _, job = send_json("POST", base, "/api/deck/pdf", token)
        return status, job, None
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read() or b"null"), int(error.headers.get("Retry-After", "0"))


def wait_pdf(base, token, job, interval=0.1):
    while job["status"] not in ("READY", "FAILED"):
        time.sleep(interval)
        job = json.loads(call("GET", f"{base}/api/deck/pdf/{job['id']}", token)[2])
    return job


def percentile(sorted_values, p):
    return sorted_values[min(len(sorted_values) - 1, int(len(sorted_values) * p))]


class DeckReader:
    """측정하는 동안 덱 조회를 0.05초마다 보낸다(렌더링이 다른 API를 느리게 하는지)."""

    def __init__(self, base, token):
        self.base, self.token = base, token
        self.latencies, self.errors, self.stop = [], 0, threading.Event()
        self.thread = threading.Thread(target=self.run, daemon=True)

    def run(self):
        while not self.stop.is_set():
            begin = time.monotonic()
            try:
                call("GET", self.base + "/api/deck", self.token, timeout=5)
                self.latencies.append(time.monotonic() - begin)
            except Exception:
                self.errors += 1
            time.sleep(0.05)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *exc):
        self.stop.set()
        self.thread.join()

    def summary(self):
        values = sorted(self.latencies)
        if not values:
            return f"모두 실패({self.errors}번)"
        return (f"{len(values)}번, p50 {percentile(values, 0.5) * 1000:.0f}ms, p95 {percentile(values, 0.95) * 1000:.0f}ms, "
                f"최대 {values[-1] * 1000:.0f}ms, 실패 {self.errors}번")


class Gotenberg:
    """Gotenberg 컨테이너의 메모리(cgroup). 컨테이너 안의 크롬 프로세스를 모두 합친 값이다."""

    def __init__(self, project):
        self.container = subprocess.run(["docker", "compose", "-p", project, "ps", "-q", "gotenberg"],
                                        capture_output=True, text=True).stdout.strip()

    def restart(self):
        # 최대 메모리 기록(memory.peak)은 컨테이너가 뜬 뒤부터 쌓인다. 구간별로 보려고 새로 띄운다.
        subprocess.run(["docker", "restart", self.container], capture_output=True)
        while "healthy" not in self.state("{{.State.Health.Status}}") or "unhealthy" in self.state("{{.State.Health.Status}}"):
            time.sleep(0.5)

    def state(self, template):
        return subprocess.run(["docker", "inspect", "-f", template, self.container], capture_output=True, text=True).stdout.strip()

    def read(self, name):
        out = subprocess.run(["docker", "exec", self.container, "cat", "/sys/fs/cgroup/" + name], capture_output=True, text=True).stdout.strip()
        return int(out) / 1024 / 1024 if out.isdigit() else float("nan")

    def report(self, label):
        limit = int(self.state("{{.HostConfig.Memory}}")) / 1024 / 1024
        print(f"Gotenberg 메모리({label}): 최대 {self.read('memory.peak'):.0f}MiB, 지금 {self.read('memory.current'):.0f}MiB, "
              f"상한 {limit:.0f}MiB, 재시작 횟수/OOMKilled {self.state('{{.RestartCount}} {{.State.OOMKilled}}')}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("photos")
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--decks", type=int, default=10)
    parser.add_argument("--project", default="simply-slides")
    args = parser.parse_args()
    base = args.base
    photos = sorted(pathlib.Path(args.photos).glob("*.jpg"))[:20]
    gotenberg = Gotenberg(args.project)

    # 준비: 덱 (1 + N)개. 같은 사진 파일은 내용 해시가 같아서 변환은 첫 덱에서만 일어난다.
    begin = time.monotonic()
    tokens = [make_deck(base, photos, number) for number in range(args.decks + 1)]
    print(f"준비: 덱 {len(tokens)}개(슬라이드 {SLIDES}장, 사진 {len(photos)}장), {time.monotonic() - begin:.0f}초")

    # 예열: 크롬은 첫 요청 때 뜬다. 작은 덱 하나로 띄워 둔다.
    gotenberg.restart()
    _, _, small = send_json("POST", base, "/api/decks", None, {"title": "예열", "coverTitle": "예열"})
    wait_pdf(base, small["editToken"], request_pdf(base, small["editToken"])[1])
    with DeckReader(base, tokens[0]) as idle:
        time.sleep(5)
    print("덱 조회(아무것도 만들지 않을 때):", idle.summary())
    gotenberg.report("예열 뒤")

    # 1. PDF 한 개
    single = tokens[0]
    begin = time.monotonic()
    status, job, _ = request_pdf(base, single)
    job = wait_pdf(base, single, job)
    first = time.monotonic() - begin
    size = len(call("GET", job["downloadUrl"], timeout=60)[2]) if job["status"] == "READY" else 0
    print(f"PDF 한 개: 응답 {status}, {job['status']}, 요청부터 READY까지 {first:.2f}초, 파일 {size / 1024 / 1024:.1f}MB")
    gotenberg.report("PDF 한 개 뒤")

    # 2. 같은 버전 재요청
    repeats = []
    for _ in range(20):
        begin = time.monotonic()
        status, again, _ = request_pdf(base, single)
        repeats.append(time.monotonic() - begin)
        assert status == 200 and again["id"] == job["id"], "같은 버전인데 새 작업이 생겼다"
    repeats.sort()
    print(f"같은 버전 재요청: 응답 200, 20번의 중앙값 {percentile(repeats, 0.5) * 1000:.0f}ms, 최대 {repeats[-1] * 1000:.0f}ms "
          f"(첫 요청 {first * 1000:.0f}ms)")

    # 3. 서로 다른 덱 N개를 한꺼번에
    others = tokens[1:]
    with DeckReader(base, single) as busy:
        begin = time.monotonic()
        with concurrent.futures.ThreadPoolExecutor(len(others)) as pool:
            answers = list(pool.map(lambda token: request_pdf(base, token), others))
        codes = [status for status, _, _ in answers]
        print(f"동시 {len(others)}개: 응답", {code: codes.count(code) for code in sorted(set(codes))},
              "/ Retry-After", sorted({retry for _, _, retry in answers if retry}))

        def finish(token, answer):
            status, job, retry_after = answer
            retries = 0
            while status == 503:  # 대기열이 찼다. 서버가 알려 준 시간만큼 기다렸다가 다시 보낸다
                time.sleep(retry_after)
                retries += 1
                status, job, retry_after = request_pdf(base, token)
            return wait_pdf(base, token, job)["status"], retries, time.monotonic() - begin

        with concurrent.futures.ThreadPoolExecutor(len(others)) as pool:
            results = list(pool.map(finish, others, answers))
    accepted = [elapsed for (_, retries, elapsed) in results if retries == 0]
    statuses = [status for status, _, _ in results]
    print(f"처음에 받은 {len(accepted)}개가 모두 끝남: {max(accepted):.1f}초 / "
          f"거절된 것까지 다시 보내 {len(results)}개가 모두 끝남: {max(elapsed for _, _, elapsed in results):.1f}초")
    print("마지막 상태:", {status: statuses.count(status) for status in set(statuses)},
          "/ 다시 보낸 횟수(덱별):", [retries for _, retries, _ in results])
    print("덱 조회(PDF를 만드는 동안):", busy.summary())
    gotenberg.report(f"동시 {len(others)}개 뒤")


if __name__ == "__main__":
    main()
