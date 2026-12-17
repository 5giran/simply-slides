# 큰 이미지 동시 처리 측정

[성능 측정 계획](../../docs/perf-plan.md) 3번을 재는 도구. 결과는 [성능 측정 3](../../docs/performance.md)에 있다.

- 부하: 6000x8000(48MP) JPEG 20장과 20000x20000 PNG(압축 폭탄) 1장을 미리 올려 두고, 완료 알림 21개를 한꺼번에 보낸다.
- 조건: 앱 컨테이너 메모리 1g, 힙 512m(`.env`), CPU 2개(`compose.perf.yaml`). 저장소는 compose의 MinIO.
- 재는 것: 이미지별 마지막 상태, 모두 끝나는 데 걸린 시간, 처리 중 `GET /api/deck`의 p50·p95, GC 로그의 최대 힙 사용량과 멈춤 시간, `OutOfMemoryError` 수, 컨테이너 최대 메모리.

```bash
cp .env.example .env
java -Xmx2g perf/image-load/GenerateImages.java /tmp/perf-files        # 부하 파일 만들기 (약 160MB)
docker compose -f compose.yaml -f perf/image-load/compose.perf.yaml up -d --build --wait
python3 perf/image-load/load.py /tmp/perf-files                         # 파이썬 표준 라이브러리만 쓴다
```

- 다시 잴 때는 앱을 새로 띄우고(`up -d --force-recreate app`) 작은 이미지 한 장으로 예열한 뒤 잰다.
- 같은 파일을 다시 올리면 내용 해시가 같아서 변환을 건너뛴다. 실행 사이에 `deck`과 `image_file` 행을 지우거나 `docker compose down -v`로 처음부터 띄운다.
- 개선 전 수치는 상한을 넣기 전 커밋으로 이미지를 만들어 같은 방법으로 쟀다.
