# 소재 검색 캐시 측정

[성능 측정 계획](../../docs/perf-plan.md) 7번을 재는 도구. 결과는 [성능 측정 7](../../docs/performance.md)에 있다.

- 부하: 동시 사용자 30명이 2분 동안 검색한다. 검색어는 50개이고 자주 쓰는 10개가 요청의 70%다. 사용자 한 명은 "검색 → 응답 → 1초 쉼"을 되풀이한다.
- 외부: 가짜 Pixabay(`fake_pixabay.py`). 요청마다 300ms 뒤에 사진 20장을 돌려주고 받은 호출 수를 센다. 실제 Pixabay 한도(1분 100회)를 쓰지 않고, 외부 응답 시간을 고정해 우리 쪽 변화만 본다.
- 조건: 앱에 CPU 2개(`compose.perf.yaml`), 컨테이너 메모리 1g, 힙 512m(`.env`). Redis는 compose의 것.
- 재는 것: 응답 시간 p50·p95, 가짜 Pixabay가 받은 호출 수, 캐시 적중률(1 - 호출 수 / 요청 수).
- 15초 예열한 뒤 3번 재고 중앙값을 낸다. 매번 Redis를 비우고 시작한다(캐시가 빈 상태에서 출발).

```bash
cp .env.example .env
docker compose -f compose.yaml -f perf/stock-search/compose.perf.yaml up -d --build --wait
python3 perf/stock-search/load.py                                       # 파이썬 표준 라이브러리만 쓴다
```

같은 검색어가 한꺼번에 몰릴 때(계획 7번의 확장, 동시 요청 합치기)는 `burst.py`로 잰다. 스레드 N개가 모두 준비된 뒤 함께 출발해 같은 검색어를 보내고, 가짜 Pixabay가 받은 호출 수와 응답 시간을 적는다. 다른 검색어로 예열한 뒤 5번 재고, 매번 Redis를 비운다.

```bash
python3 perf/stock-search/burst.py --concurrency 50
python3 perf/stock-search/burst.py --concurrency 10
```

- k6 대신 파이썬 스크립트를 썼다. 사용자 30명이 1초에 한 번씩 보내는 부하라서 스레드 30개로 충분하고, 다른 측정 도구(`perf/image-load`, `perf/pdf-load`)와 같은 방식이라 설치할 것이 없다.
- compose 프로젝트 이름이나 포트를 바꿔 띄웠으면 `--project`, `--base`, `--fake`로 알려 준다(가짜 Pixabay의 호스트 포트는 `FAKE_PIXABAY_PORT`, 기본 8089).
- "개선 전"은 캐시를 넣기 직전 커밋에서, "개선 후"는 캐시를 넣은 커밋에서 같은 명령으로 쟀다.
