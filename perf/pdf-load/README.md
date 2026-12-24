# PDF 생성 측정

[성능 측정 계획](../../docs/perf-plan.md) 8번을 재는 도구. 결과는 [성능 측정 8](../../docs/performance.md)에 있다.

- 데이터: 슬라이드 30장(앞표지, 사진 꽉 20장, 한 문장 8장, 뒷표지)짜리 덱 11개. 사진은 4000x3000 JPEG 20장이고 PDF에는 서버가 만든 1080 크기가 들어간다.
- 부하: 덱 하나의 PDF를 만들고(한 개), 같은 요청을 20번 다시 보내고(같은 버전 재요청), 나머지 덱 10개의 PDF를 한꺼번에 요청한다(동시 10개). 거절된 요청(503)은 `Retry-After`만큼 기다렸다가 다시 보낸다.
- 조건: Gotenberg 컨테이너 메모리 1g(`.env`), 앱과 Gotenberg에 CPU 2개씩(`compose.perf.yaml`). 저장소는 compose의 MinIO.
- 재는 것: 요청부터 READY까지 걸린 시간, Gotenberg 컨테이너의 최대 메모리(cgroup `memory.peak`), 받은 요청과 거절된 요청의 수, 모두 끝나는 시간, PDF를 만드는 동안 `GET /api/deck`의 p50·p95, 재시작·OOM 여부.

```bash
cp .env.example .env
java perf/pdf-load/GeneratePhotos.java /tmp/perf-photos                 # 사진 20장 만들기 (약 40MB)
docker compose -f compose.yaml -f perf/pdf-load/compose.perf.yaml up -d --build --wait
python3 perf/pdf-load/load.py /tmp/perf-photos                          # 파이썬 표준 라이브러리만 쓴다
```

- 크롬은 첫 요청 때 뜬다. 스크립트가 Gotenberg를 새로 띄우고 작은 덱 하나로 예열한 뒤에 잰다(최대 메모리 기록이 컨테이너가 뜬 뒤부터 쌓이기 때문이다).
- 덱마다 같은 사진 파일을 올린다. 내용 해시가 같아서 변환은 첫 덱에서만 일어나고, 덱은 서로 다르므로 PDF는 덱마다 새로 만든다.
- 동시에 그리는 수를 바꿔 잴 때는 앱(`APP_PDF_CONCURRENCY`)과 Gotenberg(`CHROMIUM_MAX_CONCURRENCY`)를 같은 값으로 띄운다.
- compose 프로젝트 이름이나 포트를 바꿔 띄웠으면 `--project`와 `--base`로 알려 준다.

## PDF의 사진: 방법 고르기 (#54)

PDF에 사진을 넣는 방법의 후보를 재는 도구 두 개. 결과는 [성능 측정: PDF의 사진](../../docs/performance.md#pdf의-사진-방법-고르기)에 있다.

- 데이터: 휴대폰 사진 10장([perf/image-size](../image-size)의 `fetch_samples.py`가 받는다)을 자리를 바꿔 가며 16:9로 잘라 만든 서로 다른 300장.
- 덱: 100장에 사진 300장(사진 꽉 + 구성원이 6명인 장 40장), 100장에 사진 100장(모두 사진 꽉).
- 재는 것: 걸린 시간, PDF 크기, Gotenberg 컨테이너의 메모리(파일 캐시를 뺀 값의 최댓값, cgroup `memory.peak`), 강제 종료(OOM) 횟수.

```bash
# 1. 사진 만들기: <작업 폴더>/originals(앱에 올릴 300장)와 site/img(크기별 WebP·JPEG). Pillow와 cwebp가 필요하다
python3 perf/image-size/fetch_samples.py
python3 perf/pdf-load/candidates.py prepare perf/image-size/samples /tmp/pdf-photos

# 2. 후보 비교: 앱 없이 Gotenberg만 띄운다. 후보마다 한 번씩 그린다
python3 perf/pdf-load/candidates.py measure /tmp/pdf-photos --limit 4g      # 필요한 메모리 보기
python3 perf/pdf-load/candidates.py measure /tmp/pdf-photos --limit 1g      # 운영 상한에서 되는지 보기

# 3. 앱을 거쳐 재기: 가장 무거운 덱 두 개를 API로 만들고 PDF를 만든다
docker compose -f compose.yaml -f perf/pdf-load/compose.perf.yaml up -d --build --wait
python3 perf/pdf-load/heavy.py /tmp/pdf-photos/originals --runs 3 --save /tmp/pdf-after
```

- `candidates.py`의 후보 이름: `webp-1080`(고치기 전)\~`webp-1920`은 그 폭의 WebP를 그대로 넣는다. `webp-1920-chunks`는 네 묶음으로 그려 합친다. `webp-fit`·`jpeg-file-fit`·`to-jpeg-fit`은 칸에 맞춘 크기(사진 꽉 1920, 구성원 480)이고 각각 WebP 그대로, 미리 만든 JPEG 파일, 화면이 JPEG으로 바꾸기다. `--only 이름,이름`으로 고른다.
- `heavy.py`는 만든 덱의 편집 토큰을 `--tokens` 파일(기본 `/tmp/heavy-tokens.json`)에 남긴다. 다른 커밋의 앱으로 바꿔 띄우고 다시 돌리면 같은 덱으로 잰다(덱 제목을 고쳐 버전을 올리므로 PDF는 새로 만든다). 로컬 스택의 토큰이다.
- 다른 스택과 함께 띄울 때는 `candidates.py`의 컨테이너 이름과 포트를 `CANDIDATES_PREFIX`, `CANDIDATES_PORT`로 바꾼다.
