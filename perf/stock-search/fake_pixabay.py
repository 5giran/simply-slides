#!/usr/bin/env python3
"""측정용 가짜 Pixabay. 요청마다 정해진 시간(기본 300ms)을 기다렸다가 사진 20장을 돌려주고, 받은 호출 수를 센다.

실제 Pixabay를 쓰지 않는 이유: 한도(1분 100회)를 측정에 쓰지 않고, 외부 응답 시간을 고정해야 우리 쪽 변화만 보인다.
응답의 칸 이름은 실제 Pixabay 응답과 같다(src/test/resources/pixabay/search.json).

  GET  /api/?key=&q=&page=...  검색 응답(지연 뒤)
  GET  /calls                  지금까지 받은 검색 호출 수
  POST /reset                  호출 수를 0으로
파이썬 표준 라이브러리만 쓴다.
"""
import json
import os
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DELAY = float(os.environ.get("FAKE_PIXABAY_DELAY_MS", "300")) / 1000
PER_PAGE = 20

calls = 0
lock = threading.Lock()


def hits(query, page):
    photos = []
    for i in range(PER_PAGE):
        photo_id = (hash(query) % 100000) * 1000 + page * PER_PAGE + i
        photos.append({
            "id": photo_id,
            "pageURL": f"https://pixabay.com/photos/perf-{photo_id}/",
            "type": "photo",
            "tags": query,
            "previewURL": f"https://cdn.pixabay.com/photo/2013/05/26/12/14/perf-{photo_id}_150.jpg",
            "previewWidth": 150, "previewHeight": 100,
            "webformatURL": f"https://pixabay.com/get/perf{photo_id}_640.jpg",
            "webformatWidth": 640, "webformatHeight": 427,
            "largeImageURL": f"https://pixabay.com/get/perf{photo_id}_1280.jpg",
            "imageWidth": 4000, "imageHeight": 2667, "imageSize": 2000000,
            "views": 1, "downloads": 1, "collections": 1, "likes": 1, "comments": 1,
            "user_id": 817, "user": "perf", "userImageURL": "",
            "userURL": "https://pixabay.com/users/817/",
        })
    return photos


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self):
        global calls
        url = urllib.parse.urlsplit(self.path)
        if url.path == "/calls":
            return self.reply(200, {"calls": calls})
        if url.path != "/api/":
            return self.reply(404, {})
        params = urllib.parse.parse_qs(url.query)
        with lock:
            calls += 1
        time.sleep(DELAY)
        query = params.get("q", [""])[0]
        page = int(params.get("page", ["1"])[0])
        self.reply(200, {"total": 5000, "totalHits": 500, "hits": hits(query, page)})

    def do_POST(self):
        global calls
        if urllib.parse.urlsplit(self.path).path == "/reset":
            with lock:
                calls = 0
            return self.reply(200, {"calls": 0})
        self.reply(404, {})

    def reply(self, status, payload):
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, *args):  # 요청마다 한 줄씩 찍지 않는다
        pass


if __name__ == "__main__":
    # 기다리는 연결의 줄(backlog)을 넉넉히 둔다. 기본값(5)이면 동시 연결이 몰릴 때 가짜 서버가 병목이 된다.
    ThreadingHTTPServer.request_queue_size = 256
    ThreadingHTTPServer(("0.0.0.0", 8000), Handler).serve_forever()
