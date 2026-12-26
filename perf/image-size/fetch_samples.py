#!/usr/bin/env python3
"""표본 가운데 받아 오는 32장을 받는다 (perf/image-size/README.md). 나머지 8장은 make_screens.sh가 만든다.

samples.tsv의 주소에서 받아 SHA-1이 목록과 같은지 확인한다. 이미 있고 해시가 같으면 건너뛴다.
파이썬 표준 라이브러리만 쓴다.

  python3 perf/image-size/fetch_samples.py [받을 폴더]
"""
import hashlib
import pathlib
import sys
import time
import urllib.error
import urllib.request

HERE = pathlib.Path(__file__).parent


def main():
    target = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else HERE / "samples"
    target.mkdir(parents=True, exist_ok=True)
    for line in (HERE / "samples.tsv").read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        name, _kind, _device, _license, sha1, url, _page = line.split("\t")
        path = target / name
        if path.exists() and hashlib.sha1(path.read_bytes()).hexdigest() == sha1:
            print(f"있음: {name}")
            continue
        data = download(url)
        if hashlib.sha1(data).hexdigest() != sha1:
            sys.exit(f"{name}: 받은 파일의 SHA-1이 목록과 다르다. 원본이 바뀌었으면 samples.tsv를 고친다.")
        path.write_bytes(data)
        print(f"받음: {name} ({len(data) / 1024 / 1024:.2f}MB)")
        time.sleep(5)  # 한꺼번에 몰아 받지 않는다


def download(url):
    # Wikimedia는 User-Agent가 없는 요청을 거절하고, 원본을 잇달아 받으면 429로 답한다. 기다렸다가 다시 받는다.
    request = urllib.request.Request(url, headers={"User-Agent": "image-benchmark-script/1.0"})
    for attempt in range(6):
        try:
            with urllib.request.urlopen(request, timeout=120) as response:
                return response.read()
        except urllib.error.HTTPError as error:
            if error.code != 429 or attempt == 5:
                raise
            wait = int(error.headers.get("Retry-After") or 30)
            print(f"429: {wait}초 기다린다")
            time.sleep(wait)


if __name__ == "__main__":
    main()
