#!/usr/bin/env python3
"""성능 측정 계획 6번의 견줄 기준: 원본을 그대로 보여 주는 쪽 (perf/image-size/README.md).

표본 40장을 다섯 번씩, 올린 파일 그대로 <img>에 넣은 쪽 하나를 만든다. 크기별 파일도 srcset도 지연 로딩도 없다.
같은 파일을 다섯 번 받게 하려고 주소 끝에 ?copy=N을 붙인다(브라우저는 주소가 다르면 따로 받는다).
만든 폴더를 정적 서버로 열고 scroll.mjs로 잰다. 파이썬 표준 라이브러리만 쓴다.

  python3 perf/image-size/make_original_page.py <표본 폴더> <만들 폴더>
  python3 -m http.server 8090 --bind 127.0.0.1 --directory <만들 폴더>
  node perf/image-size/scroll.mjs http://127.0.0.1:8090/ --visits 1
"""
import pathlib
import sys

COPIES = 5


def main():
    samples, out = pathlib.Path(sys.argv[1]).resolve(), pathlib.Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    link = out / "samples"
    if not link.exists():
        link.symlink_to(samples, target_is_directory=True)
    files = sorted(p.name for p in samples.iterdir() if p.suffix.lower() in (".jpg", ".jpeg", ".png"))
    images = "\n".join(f'<img src="samples/{name}?copy={copy}" alt="">' for copy in range(COPIES) for name in files)
    (out / "index.html").write_text(
        '<!doctype html>\n<meta charset="utf-8">\n<meta name="viewport" content="width=device-width, initial-scale=1">\n'
        "<title>원본 그대로</title>\n<style>body { margin: 0 } img { display: block; width: 100%; height: auto; margin-bottom: 4px }</style>\n"
        + images + "\n", encoding="utf-8")
    print(f"{out / 'index.html'}: <img> {len(files) * COPIES}개")


if __name__ == "__main__":
    main()
