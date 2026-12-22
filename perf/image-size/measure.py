#!/usr/bin/env python3
"""휴대폰 사진 업로드 한 장의 용량과 시간 (perf/image-size/README.md).

폴더의 사진을 한 장씩 차례로 올리고, 장마다 올린 파일의 용량, 저장된 크기별 WebP 용량, 단계별 시간을 잰다.
단계: 업로드 주소 발급 → 저장소로 PUT → 완료 알림 → 처리(READY가 될 때까지).
먼저 같은 사진으로 한 바퀴 예열하고, --runs 번 되풀이해 장마다 시간의 중앙값을 쓴다.
결과는 Markdown 표로 출력한다. 파이썬 표준 라이브러리만 쓴다.

  python3 perf/image-size/measure.py <사진 폴더> [--base http://localhost:8080] [--runs 3] [--json 결과.json]
"""
import argparse
import json
import os
import pathlib
import statistics
import sys
import time
import urllib.error
import urllib.request

# WebP 원본은 받지 않는다. 아래 salted()처럼 끝에 바이트를 붙일 수 없는 형식이다.
CONTENT_TYPES = {".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png"}
# 처리 결과를 조회하는 간격. 처리 시간은 이 간격만큼 길게 재질 수 있다.
POLL_SECONDS = 0.02
# 서버의 처리 상한(한 장에 30초)보다 길게 기다린다.
PROCESS_TIMEOUT_SECONDS = 60
TIMINGS = ["issue_ms", "put_ms", "complete_ms", "process_ms", "total_ms"]


def call(method, url, token=None, body=None, headers=None, timeout=30):
    request = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    if token:
        request.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, response.read(), response.headers
    except urllib.error.HTTPError as error:
        sys.exit(f"{method} {url.split('?')[0]} → {error.code} {error.read().decode(errors='replace')[:300]}")


def post_json(base, path, token, payload):
    _, body, _ = call("POST", base + path, token, json.dumps(payload).encode(), {"Content-Type": "application/json"})
    return json.loads(body)


def upload(base, token, content_type, data):
    """한 장을 올리고 READY가 될 때까지 기다린다. 단계별 시간(ms)과 이미지 응답을 돌려준다."""
    started = time.perf_counter()
    issued = post_json(base, "/api/deck/images/uploads", token, {"contentType": content_type, "size": len(data)})
    after_issue = time.perf_counter()
    call("PUT", issued["uploadUrl"], body=data, headers={"Content-Type": content_type}, timeout=120)
    after_put = time.perf_counter()
    call("POST", f"{base}/api/deck/images/{issued['id']}/complete", token)
    after_complete = time.perf_counter()
    while True:
        image = json.loads(call("GET", f"{base}/api/deck/images/{issued['id']}", token)[1])
        if image["status"] in ("READY", "FAILED"):
            break
        if time.perf_counter() - after_complete > PROCESS_TIMEOUT_SECONDS:
            sys.exit(f"{PROCESS_TIMEOUT_SECONDS}초 안에 처리가 끝나지 않았다: 이미지 {issued['id']}")
        time.sleep(POLL_SECONDS)
    finished = time.perf_counter()
    if image["status"] == "FAILED":
        sys.exit(f"처리 실패: 이미지 {issued['id']} {image.get('failureReason')}")
    timings = {
        "issue_ms": (after_issue - started) * 1000,
        "put_ms": (after_put - after_issue) * 1000,
        "complete_ms": (after_complete - after_put) * 1000,
        "process_ms": (finished - after_complete) * 1000,
        "total_ms": (finished - started) * 1000,
    }
    return timings, image


def stored_bytes(url):
    """공개 주소에서 크기별 WebP의 용량을 읽는다(본문은 받지 않는다)."""
    _, _, headers = call("HEAD", url)
    return int(headers["Content-Length"])


def salted(data):
    """같은 그림, 다른 해시. 서버는 내용 해시가 같은 파일의 변환을 건너뛰므로, 되풀이할 때마다 끝에 임의의 16바이트를 붙인다.
    JPEG와 PNG는 끝 표시 뒤의 바이트를 디코더가 읽지 않는다. 표의 올린 파일 용량은 붙이기 전의 값이다."""
    return data + os.urandom(16)


def measure(args):
    files = sorted(p for p in pathlib.Path(args.files).iterdir() if p.suffix.lower() in CONTENT_TYPES)
    if not files:
        sys.exit(f"{args.files}에 사진(jpg, png)이 없다")
    deck = post_json(args.base, "/api/decks", None, {"title": "용량 측정", "coverTitle": "용량 측정"})
    token = deck["editToken"]
    originals = {path.name: path.read_bytes() for path in files}
    content_types = {path.name: CONTENT_TYPES[path.suffix.lower()] for path in files}

    # 예열: 잴 사진과 같은 사진으로 한 바퀴 돈다(JIT, 커넥션 풀, 디코더·cwebp 첫 실행). 수치에는 넣지 않는다.
    for name, data in originals.items():
        upload(args.base, token, content_types[name], salted(data))
    print(f"예열: {len(files)}장", file=sys.stderr)

    rows = {name: {"name": name, "original_bytes": len(data), "runs": []} for name, data in originals.items()}
    for run in range(args.runs):
        for name, data in originals.items():
            timings, image = upload(args.base, token, content_types[name], salted(data))
            row = rows[name]
            row["runs"].append(timings)
            variants = {str(v["width"]): stored_bytes(v["url"]) for v in image["variants"]}
            # 같은 그림이면 변환 결과도 같아야 한다. 다르면 표의 용량이 실행마다 달라진다는 뜻이라 멈춘다.
            if row.get("variants", variants) != variants:
                sys.exit(f"{name}: 실행마다 변환 결과의 용량이 다르다 {row['variants']} != {variants}")
            row.update(width=image["width"], height=image["height"], variants=variants)
        print(f"실행 {run + 1}/{args.runs} 끝", file=sys.stderr)

    for row in rows.values():
        for key in TIMINGS:
            row[key] = statistics.median(run[key] for run in row["runs"])
        row["stored_bytes"] = sum(row["variants"].values())
    result = {"base": args.base, "runs": args.runs, "images": list(rows.values())}
    if args.json:
        pathlib.Path(args.json).write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    report(result)


def mb(size):
    return f"{size / 1024 / 1024:.2f}MB"


def kb(size):
    return f"{size / 1024:.0f}KB"


def report(result):
    images = result["images"]
    widths = sorted({int(w) for image in images for w in image["variants"]})
    print(f"\n장별 (시간은 {result['runs']}번의 중앙값, ms)\n")
    print("| 사진 | 가로x세로 | 올린 파일 | " + " | ".join(f"{w}.webp" for w in widths)
          + " | WebP 합계 | 주소 발급 | PUT | 완료 알림 | 처리 | 합계 |")
    print("|---|---|--:|" + "--:|" * (len(widths) + 6))
    for image in images:
        cells = [kb(image["variants"][str(w)]) if str(w) in image["variants"] else "-" for w in widths]
        print(f"| {image['name']} | {image['width']}x{image['height']} | {mb(image['original_bytes'])} | "
              + " | ".join(cells) + f" | {kb(image['stored_bytes'])} | "
              + " | ".join(f"{image[key]:.0f}" for key in TIMINGS) + " |")

    def line(label, values, fmt):
        return f"| {label} | {fmt(statistics.mean(values))} | {fmt(min(values))} | {fmt(max(values))} |"

    print(f"\n요약 ({len(images)}장)\n")
    print("| 항목 | 평균 | 최소 | 최대 |")
    print("|---|--:|--:|--:|")
    print(line("올린 파일 용량", [i["original_bytes"] for i in images], mb))
    for w in widths:
        values = [i["variants"][str(w)] for i in images if str(w) in i["variants"]]
        print(line(f"저장된 용량: 가로 {w} WebP", values, kb))
    print(line("저장된 용량: WebP 합계", [i["stored_bytes"] for i in images], kb))
    labels = {"issue_ms": "업로드 주소 발급", "put_ms": "저장소로 PUT", "complete_ms": "완료 알림",
              "process_ms": "처리(완료 알림 응답 → READY)", "total_ms": "합계(주소 발급 → READY)"}
    for key in TIMINGS:
        print(line(f"시간: {labels[key]}", [i[key] for i in images], lambda v: f"{v:.0f}ms"))
    # 올린 파일보다 큰 크기는 만들지 않으므로, 그 크기가 있는 사진끼리만 견준다.
    print()
    for w in widths:
        having = [i for i in images if str(w) in i["variants"]]
        ratio = sum(i["variants"][str(w)] for i in having) / sum(i["original_bytes"] for i in having)
        print(f"가로 {w} WebP는 올린 파일의 {ratio * 100:.1f}% ({len(having)}장의 합 기준)")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("files", help="사진 폴더")
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--json", help="원본 수치를 남길 파일")
    measure(parser.parse_args())


if __name__ == "__main__":
    main()
