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
