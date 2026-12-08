#!/usr/bin/env python3
"""성능 측정 계획 3번: 큰 이미지 동시 처리 (docs/perf-plan.md).

48MP JPEG 여러 장과 압축 폭탄 PNG 한 장을 올려 두고, 완료 알림을 한꺼번에 보낸다.
모든 이미지가 READY/FAILED로 끝날 때까지 걸린 시간, 처리 중 덱 조회(GET /api/deck)의 응답 시간,
GC 로그에서 읽은 최대 힙 사용량, OOM 여부를 출력한다. 파이썬 표준 라이브러리만 쓴다.

  python3 perf/image-load/load.py <파일 폴더> [--base http://localhost:8080] [--timeout 600]
"""
import argparse
import concurrent.futures
import json
import pathlib
import re
import subprocess
import threading
import time
import urllib.error
import urllib.request

CONTENT_TYPES = {".jpg": "image/jpeg", ".png": "image/png", ".webp": "image/webp"}


def call(method, url, token=None, body=None, headers=None, timeout=10):
    request = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    if token:
        request.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, response.read()


def post_json(base, path, token, payload):
    status, body = call("POST", base + path, token, json.dumps(payload).encode(),
                        {"Content-Type": "application/json"})
    return json.loads(body)


def compose(*args):
    command = ["docker", "compose", "-f", "compose.yaml", "-f", "perf/image-load/compose.perf.yaml", *args]
    return subprocess.run(command, capture_output=True, text=True).stdout


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("files")
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--timeout", type=int, default=600)
    args = parser.parse_args()
    files = sorted(p for p in pathlib.Path(args.files).iterdir() if p.suffix in CONTENT_TYPES)

    deck = post_json(args.base, "/api/decks", None, {"title": "부하", "coverTitle": "부하"})
    token = deck["editToken"]

    # 1. 미리 올려 둔다. 재려는 것은 처리이지 업로드가 아니다.
    image_ids = {}
    for path in files:
        data = path.read_bytes()
        content_type = CONTENT_TYPES[path.suffix]
        upload = post_json(args.base, "/api/deck/images/uploads", token,
                           {"contentType": content_type, "size": len(data)})
        call("PUT", upload["uploadUrl"], body=data, headers={"Content-Type": content_type}, timeout=60)
        image_ids[upload["id"]] = path.name
    print(f"올림: {len(files)}개")
    started_log = time.strftime("%Y-%m-%dT%H:%M:%S")

    # 2. 처리하는 동안 덱 조회를 0.1초마다 보낸다(다른 API가 계속 응답하는지).
    latencies, read_errors, stop = [], [], threading.Event()

    def read_deck():
        while not stop.is_set():
            begin = time.monotonic()
            try:
                call("GET", args.base + "/api/deck", token, timeout=5)
                latencies.append(time.monotonic() - begin)
            except Exception as error:  # 시간 초과, 연결 거부(컨테이너 재시작), 5xx
                read_errors.append(type(error).__name__)
            time.sleep(0.1)

    reader = threading.Thread(target=read_deck, daemon=True)
    reader.start()

    # 3. 완료 알림을 한꺼번에 보낸다.
    begin = time.monotonic()

    def complete(image_id):
        try:
            return call("POST", f"{args.base}/api/deck/images/{image_id}/complete", token)[0]
        except urllib.error.HTTPError as error:
            return error.code
        except Exception as error:
            return type(error).__name__

    with concurrent.futures.ThreadPoolExecutor(len(image_ids)) as pool:
        accepted = list(pool.map(complete, image_ids))
    print("완료 알림 응답:", {code: accepted.count(code) for code in set(accepted)})

    # 4. 모두 끝날 때까지 상태를 조회한다.
    statuses = {}
    while time.monotonic() - begin < args.timeout:
        try:
            images = json.loads(call("GET", args.base + "/api/deck/images", token, timeout=5)[1])
            statuses = {image["id"]: (image["status"], image.get("failureReason")) for image in images}
            if all(status in ("READY", "FAILED") for status, _ in statuses.values()):
                break
        except Exception:
            pass
        time.sleep(0.5)
    elapsed = time.monotonic() - begin
    stop.set()
    reader.join()

    # 5. 결과
    summary = {}
    for image_id, (status, reason) in statuses.items():
        key = status + (f"({reason})" if reason else "")
        summary[key] = summary.get(key, 0) + 1
    finished = all(status in ("READY", "FAILED") for status, _ in statuses.values()) and bool(statuses)
    print("이미지 상태:", summary)
    for image_id, (status, reason) in statuses.items():
        if image_ids.get(image_id, "").startswith("bomb"):
            print("압축 폭탄:", status, reason)
    print(f"모두 끝나는 데 걸린 시간: {elapsed:.1f}초" if finished else f"{args.timeout}초 안에 끝나지 않음")
    latencies.sort()
    if latencies:
        p50 = latencies[len(latencies) // 2]
        p95 = latencies[int(len(latencies) * 0.95)]
        print(f"덱 조회: {len(latencies)}번 성공, p50 {p50 * 1000:.0f}ms, p95 {p95 * 1000:.0f}ms, "
              f"최대 {latencies[-1] * 1000:.0f}ms, 실패 {len(read_errors)}번")
    else:
        print(f"덱 조회: 모두 실패 ({len(read_errors)}번)")

    logs = compose("logs", "--no-log-prefix", "--since", started_log, "app")
    # GC 로그 한 줄: "... Pause Young (Normal) (G1 Evacuation Pause) 301M->45M(512M) 12.3ms".
    # 화살표 뒤가 GC가 끝난 뒤에도 남은 양, 곧 그 순간 실제로 쓰고 있던 힙이다(화살표 앞은 치우기 전이라 쓰레기가 섞여 있다).
    after_gc = [int(m.group(1)) for m in re.finditer(r"\b\d+M->(\d+)M\(\d+M\)", logs)]
    pauses = [float(m.group(1)) for m in re.finditer(r"\bPause .*?(\d+\.\d+)ms", logs)]
    print(f"최대 힙 사용량(GC 직후): {max(after_gc) if after_gc else '?'}MB, GC {len(pauses)}번, "
          f"멈춤 합계 {sum(pauses) / 1000:.1f}초 (최대 {max(pauses) if pauses else 0:.0f}ms)")
    print("OutOfMemoryError 로그:", logs.count("OutOfMemoryError"))
    container = compose("ps", "-q", "app").strip()
    state = subprocess.run(["docker", "inspect", "-f", "{{.RestartCount}} {{.State.OOMKilled}}", container],
                           capture_output=True, text=True).stdout.strip()
    print("컨테이너 재시작 횟수 / OOMKilled:", state)
    peak = subprocess.run(["docker", "exec", container, "cat", "/sys/fs/cgroup/memory.peak"],
                          capture_output=True, text=True).stdout.strip()
    if peak:
        print(f"컨테이너 최대 메모리: {int(peak) / 1024 / 1024:.0f}MiB")


if __name__ == "__main__":
    main()
