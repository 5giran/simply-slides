#!/usr/bin/env python3
"""가장 무거운 덱의 PDF를 앱을 거쳐 만들어 보고 잰다 (docs/performance.md "PDF의 사진: 방법 고르기").

덱 두 개를 만든다. 사진은 모두 서로 다른 파일이다.
  h300: 100장, 사진 300장(덱당 상한). 표지 2장(배경 사진) + 사진 꽉 58장 + 구성원 40장(한 장에 6명)
  h100: 100장, 사진 100장. 표지 2장(배경 사진) + 사진 꽉 98장
덱마다 Gotenberg를 새로 띄워 작은 덱으로 예열한 뒤 PDF를 만들고, 요청부터 끝까지의 시간, PDF 크기,
Gotenberg 컨테이너의 메모리(상한 안에서의 최댓값, 파일 캐시를 뺀 값)와 강제 종료(OOM) 횟수를 적는다.
만든 덱의 편집 토큰은 --tokens 파일에 남겨서, 앱만 바꿔 띄우고 같은 덱으로 다시 잴 수 있다.
파이썬 표준 라이브러리만 쓴다.

  python3 perf/pdf-load/heavy.py <사진 폴더(.jpg 300장)> [--base http://localhost:8080] [--project simply-slides]
      [--tokens /tmp/heavy-tokens.json] [--runs 3] [--save <PDF를 둘 폴더>]
"""
import argparse
import json
import pathlib
import subprocess
import threading
import time
import urllib.error

from load import Gotenberg, call, request_pdf, send_json, wait_pdf

SHAPES = {"h300": (58, 40), "h100": (98, 0)}  # (사진 꽉 장 수, 구성원 장 수). 표지 2장이 더 있다
MEMBERS = 6


def upload(base, token, paths):
    """사진을 올리고 모두 READY가 되면 이미지 ID를 올린 순서대로 돌려준다."""
    ids = []
    for path in paths:
        data = path.read_bytes()
        _, _, ticket = send_json("POST", base, "/api/deck/images/uploads", token, {"contentType": "image/jpeg", "size": len(data)})
        call("PUT", ticket["uploadUrl"], body=data, headers={"Content-Type": "image/jpeg"}, timeout=60)
        while True:  # 처리 대기열이 차 있으면(503) 잠시 뒤에 다시 알린다
            try:
                call("POST", f"{base}/api/deck/images/{ticket['id']}/complete", token)
                break
            except urllib.error.HTTPError as error:
                if error.code != 503:
                    raise
                time.sleep(int(error.headers.get("Retry-After", "5")))
        ids.append(ticket["id"])
    while True:
        images = json.loads(call("GET", base + "/api/deck/images", token, timeout=30)[2])
        if all(image["status"] in ("READY", "FAILED") for image in images):
            break
        time.sleep(1)
    assert all(image["status"] == "READY" for image in images), "처리에 실패한 사진이 있다"
    return ids


def make_deck(base, shape, photos):
    full, team = SHAPES[shape]
    _, _, deck = send_json("POST", base, "/api/decks", None, {"title": f"무거운 덱 {shape}", "coverTitle": f"무거운 덱 {shape}"})
    token = deck["editToken"]
    ids = iter(upload(base, token, photos[: 2 + full + team * MEMBERS]))
    status, headers, body = call("GET", base + "/api/deck", token)
    etag, slides = headers["ETag"], json.loads(body)["slides"]

    def save(method, path, slide):
        nonlocal etag
        _, response_headers, _ = send_json(method, base, path, token, slide, {"If-Match": etag})
        etag = response_headers["ETag"]

    # 표지 두 장에 배경 사진을 넣는다(내용 전체를 바꾸는 PUT).
    for cover in (slides[0], slides[-1]):
        content = {**cover["content"], "image": {"imageId": next(ids)}}
        save("PUT", f"/api/deck/slides/{cover['id']}", {"layout": cover["layout"], "content": content})
    for number in range(full):
        save("POST", "/api/deck/slides", {"layout": "FULL_PHOTO", "content": {"image": {"imageId": next(ids)}, "caption": f"사진 {number + 1}"}})
    for number in range(team):
        members = [{"name": f"사람 {number * MEMBERS + seat + 1}", "role": "역할", "image": {"imageId": next(ids)}} for seat in range(MEMBERS)]
        save("POST", "/api/deck/slides", {"layout": "TEAM", "content": {"members": members}})
    return token


def new_version(base, token, label):
    """덱 제목을 바꿔 버전을 올린다. 같은 버전의 PDF는 다시 만들지 않기 때문이다."""
    etag = call("GET", base + "/api/deck", token)[1]["ETag"]
    send_json("PATCH", base, "/api/deck", token, {"title": label}, {"If-Match": etag})


class Sampler:
    """Gotenberg 컨테이너 안에서 0.2초마다 메모리를 읽는다. 필요한 메모리 = memory.current - 비울 수 있는 파일 캐시."""

    LOOP = ('while true; do echo "$(cat /sys/fs/cgroup/memory.current) '
            '$(grep -E "^(active_file|inactive_file) " /sys/fs/cgroup/memory.stat | cut -d" " -f2 | tr "\\n" " ")"; sleep 0.2; done')

    def __init__(self, container):
        self.need = 0
        self.process = subprocess.Popen(["docker", "exec", container, "sh", "-c", self.LOOP], stdout=subprocess.PIPE, text=True)
        self.thread = threading.Thread(target=self.read, daemon=True)
        self.thread.start()

    def read(self):
        for line in self.process.stdout:
            numbers = line.split()
            if len(numbers) == 3:
                current, active, inactive = map(int, numbers)
                self.need = max(self.need, current - active - inactive)

    def stop(self):
        self.process.kill()
        self.thread.join(timeout=2)
        return self.need / 2 ** 20


def measure(base, gotenberg, shape, token, run, save):
    new_version(base, token, f"무거운 덱 {shape} {time.time():.0f}")
    gotenberg.restart()
    _, _, small = send_json("POST", base, "/api/decks", None, {"title": "예열", "coverTitle": "예열"})
    wait_pdf(base, small["editToken"], request_pdf(base, small["editToken"])[1])
    time.sleep(1)
    sampler = Sampler(gotenberg.container)
    begin = time.monotonic()
    status, job, _ = request_pdf(base, token)
    job = wait_pdf(base, token, job, interval=0.2)
    elapsed = time.monotonic() - begin
    time.sleep(0.5)
    need = sampler.stop()
    size = 0
    if job["status"] == "READY":
        data = call("GET", job["downloadUrl"], timeout=300)[2]
        size = len(data)
        if save:
            save.mkdir(parents=True, exist_ok=True)
            (save / f"{shape}.pdf").write_bytes(data)
    events = dict(line.split() for line in subprocess.run(
        ["docker", "exec", gotenberg.container, "cat", "/sys/fs/cgroup/memory.events"], capture_output=True, text=True).stdout.splitlines())
    limit = int(gotenberg.state("{{.HostConfig.Memory}}")) / 2 ** 20
    row = {"deck": shape, "run": run, "status": job["status"], "reason": job.get("failureReason"), "seconds": round(elapsed, 1),
           "pdf_mb": round(size / 1e6, 1), "need_mib": round(need), "peak_mib": round(gotenberg.read("memory.peak")),
           "limit_mib": round(limit), "oom_kill": int(events.get("oom_kill", 0))}
    print(json.dumps(row, ensure_ascii=False), flush=True)
    return row


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("photos", type=pathlib.Path)
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--project", default="simply-slides")
    parser.add_argument("--tokens", type=pathlib.Path, default=pathlib.Path("/tmp/heavy-tokens.json"))
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--save", type=pathlib.Path)
    args = parser.parse_args()

    tokens = json.loads(args.tokens.read_text()) if args.tokens.exists() else {}
    photos = sorted(args.photos.glob("*.jpg"))
    for shape in SHAPES:
        if shape not in tokens:
            begin = time.monotonic()
            tokens[shape] = make_deck(args.base, shape, photos)
            args.tokens.write_text(json.dumps(tokens))
            print(f"준비: {shape} 덱, {time.monotonic() - begin:.0f}초", flush=True)

    gotenberg = Gotenberg(args.project)
    rows = [measure(args.base, gotenberg, shape, tokens[shape], run + 1, args.save)
            for shape in SHAPES for run in range(args.runs)]
    print("\n| 덱 | 회차 | 결과 | 시간 | PDF | 필요한 메모리 | 상한 안 최댓값 | OOM |\n|---|---|---|---|---|---|---|---|")
    for row in rows:
        result = row["status"] if row["status"] == "READY" else f"{row['status']}({row['reason']})"
        print(f"| {row['deck']} | {row['run']} | {result} | {row['seconds']}초 | {row['pdf_mb']}MB | {row['need_mib']}MiB "
              f"| {row['peak_mib']}/{row['limit_mib']}MiB | {row['oom_kill']} |")


if __name__ == "__main__":
    main()
