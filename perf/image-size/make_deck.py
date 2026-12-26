#!/usr/bin/env python3
"""성능 측정 계획 6번의 덱을 만든다: 이미지 200장, 슬라이드 100장 (perf/image-size/README.md).

표본 40장을 다섯 번씩 올려 이미지 200장을 만든다. 같은 파일은 서버가 하나로 합치므로, 파일 끝에 "copy-N"을 붙여
내용 해시만 다르게 한다(그림과 변환 결과는 같다). 화면이 보기에는 주소가 서로 다른 이미지 200장이다.
슬라이드 100장: 앞표지(배경 사진 1) + 사진 꽉 50장 + 사진+글 28장 + 구성원 20장(6명씩 120) + 뒷표지(배경 사진 1).
본문 98장의 순서는 고정된 씨앗으로 섞는다. 파이썬 표준 라이브러리만 쓴다.

  python3 perf/image-size/make_deck.py <표본 폴더> [--base http://localhost:8080] [--out 덱.json] [--each FULL_PHOTO]

--each를 주면 다른 덱을 만든다: 표본을 한 번씩만 올려, 그 레이아웃(FULL_PHOTO나 PHOTO_TEXT)의 장을 표본마다 한 장씩 둔다.
계획 2번(화면이 고르는 크기의 평균 용량)에서 쓴다.
덱.json에는 편집 토큰과 공유 토큰이 들어간다. 커밋하지 않는다.
"""
import argparse
import json
import pathlib
import random
import sys
import time
import urllib.error
import urllib.request

CONTENT_TYPES = {".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".png": "image/png"}
COPIES = 5
FULL_PHOTO, PHOTO_TEXT, TEAM = 50, 28, 20
MEMBERS_PER_TEAM = 6


def call(method, url, token=None, body=None, headers=None, timeout=60):
    request = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    if token:
        request.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return response.status, response.headers, response.read()


def send_json(method, base, path, token, payload=None, headers=None):
    body = json.dumps(payload).encode() if payload is not None else None
    _, response_headers, data = call(method, base + path, token, body,
                                     {"Content-Type": "application/json", **(headers or {})})
    return response_headers, json.loads(data) if data else None


def upload(base, token, content_type, data):
    """한 장을 올리고 완료를 알린다. 대기열이 차 있으면(503) Retry-After만큼 기다렸다가 다시 알린다."""
    _, issued = send_json("POST", base, "/api/deck/images/uploads", token, {"contentType": content_type, "size": len(data)})
    call("PUT", issued["uploadUrl"], body=data, headers={"Content-Type": content_type}, timeout=120)
    while True:
        try:
            call("POST", f"{base}/api/deck/images/{issued['id']}/complete", token)
            return issued["id"]
        except urllib.error.HTTPError as error:
            if error.code != 503:
                raise
            time.sleep(int(error.headers.get("Retry-After", "5")))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("files", help="표본 폴더")
    parser.add_argument("--base", default="http://localhost:8080")
    parser.add_argument("--out", help="토큰과 이미지 배치를 남길 파일")
    parser.add_argument("--each", choices=["FULL_PHOTO", "PHOTO_TEXT"], help="표본마다 이 레이아웃의 장을 하나씩 둔 덱을 만든다")
    args = parser.parse_args()
    files = sorted(p for p in pathlib.Path(args.files).iterdir() if p.suffix.lower() in CONTENT_TYPES)
    if args.each:
        copies, kinds, title = 1, [args.each] * len(files), f"표본 {len(files)}장"
    else:
        if len(files) * COPIES != 2 + FULL_PHOTO + PHOTO_TEXT + TEAM * MEMBERS_PER_TEAM:
            sys.exit(f"표본이 40장이어야 한다(지금 {len(files)}장)")
        copies, kinds, title = COPIES, ["FULL_PHOTO"] * FULL_PHOTO + ["PHOTO_TEXT"] * PHOTO_TEXT + ["TEAM"] * TEAM, "이미지 200장, 슬라이드 100장"
        random.Random(72).shuffle(kinds)

    _, deck = send_json("POST", args.base, "/api/decks", None, {"title": "전송량 측정", "coverTitle": title})
    token = deck["editToken"]

    # 표본을 한 바퀴씩 올린다. 올린 순서대로 슬라이드의 칸에 넣으므로 표본이 칸 종류에 고르게 섞인다.
    uploaded = []  # (덱 이미지 ID, 표본 이름)
    for copy in range(copies):
        for path in files:
            data = path.read_bytes() + f"copy-{copy}".encode()
            uploaded.append((upload(args.base, token, CONTENT_TYPES[path.suffix.lower()], data), path.name))
        print(f"올림: {len(uploaded)}장", file=sys.stderr)
    while True:
        images = json.loads(call("GET", args.base + "/api/deck/images", token)[2])
        if all(image["status"] in ("READY", "FAILED") for image in images):
            break
        time.sleep(1)
    if len(images) != len(uploaded) or any(image["status"] != "READY" for image in images):
        sys.exit("처리에 실패했거나 합쳐진 이미지가 있다")

    queue = list(uploaded)
    placed = []  # {"imageId", "sample", "slot"}

    def take(slot):
        image_id, sample = queue.pop(0)
        placed.append({"imageId": image_id, "sample": sample, "slot": slot})
        return {"imageId": image_id}

    headers, current = send_json("GET", args.base, "/api/deck", token)
    etag = headers["ETag"]
    front, back = current["slides"][0], current["slides"][-1]
    if not args.each:  # 200장 덱은 표지에도 배경 사진을 넣는다
        headers, _ = send_json("PUT", args.base, f"/api/deck/slides/{front['id']}", token,
                               {"layout": "FRONT_COVER", "content": {"title": title, "image": take("cover")}}, {"If-Match": etag})
        etag = headers["ETag"]

    for number, kind in enumerate(kinds, start=1):
        if kind == "FULL_PHOTO":
            content = {"image": take("full-photo"), "caption": f"사진 {number}"}
        elif kind == "PHOTO_TEXT":
            content = {"image": take("photo-text"), "text": f"사진을 받치는 글 {number}"}
        else:
            content = {"members": [{"name": f"구성원 {number}-{i + 1}", "role": "역할", "image": take("member")}
                                   for i in range(MEMBERS_PER_TEAM)]}
        headers, _ = send_json("POST", args.base, "/api/deck/slides", token, {"layout": kind, "content": content}, {"If-Match": etag})
        etag = headers["ETag"]
    if not args.each:
        send_json("PUT", args.base, f"/api/deck/slides/{back['id']}", token,
                  {"layout": "BACK_COVER", "content": {"message": "끝", "image": take("cover")}}, {"If-Match": etag})

    _, final = send_json("GET", args.base, "/api/deck", token)
    result = {"base": args.base, "editToken": token, "shareToken": deck["shareToken"], "shareUrl": f"{args.base}/p/{deck['shareToken']}",
              "slides": len(final["slides"]), "images": len(final["images"]), "placed": placed}
    if args.out:
        pathlib.Path(args.out).write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"슬라이드 {result['slides']}장, 이미지 {result['images']}장. 공유 보기: {result['shareUrl']}")


if __name__ == "__main__":
    main()
