# DB 중단 측정

MySQL이 멈췄을 때 요청이 얼마나 기다리는지, DB를 쓰지 않는 화면(홈)까지 느려지는지 재는 도구.

- 상태: `normal`(정상), `stop`(컨테이너를 멈춤), `pause`(연결은 살아 있는데 답이 없음).
- `single`: 멈춘 뒤 공유 덱 조회를 하나씩 5번.
- `burst`: 공유 덱 조회 300개를 한꺼번에 보내는 동안 홈을 0.1초마다 부른다(적어도 3초). 상태마다 3번 재고 중앙값을 쓴다.
- `inflight`: 조회가 흐르는 도중에 멈춘다. 1번. 커넥션 풀은 0.5초 안에 쓴 커넥션을 검사 없이 내주므로 따로 본다.
- 조건: 앱에 CPU 2개(`compose.perf.yaml`), 컨테이너 메모리 1g, 힙 512m. 클라이언트는 120초에 포기한다(`TIMEOUT`).
- 요청 횟수 제한은 올리지 않는다. 공유 덱 조회와 홈에는 제한이 없고, 덱은 실행할 때 한 번만 만든다.
- 평소 쓰는 스택과 섞이지 않게 프로젝트 이름 `simply-slides-drill`과 별도 env 파일을 쓴다. 스크립트는 이 프로젝트의 MySQL만 멈춘다.

```bash
sed -e 's/^APP_PORT=.*/APP_PORT=18080/' -e 's/^MINIO_PORT=.*/MINIO_PORT=19000/' \
    -e '/^[A-Z]/s/localhost:9000/localhost:19000/' .env.example > perf/db-outage/.env
docker compose -p simply-slides-drill --env-file perf/db-outage/.env \
    -f compose.yaml -f perf/db-outage/compose.perf.yaml up -d --build --wait app minio
python3 perf/db-outage/measure.py --label warmup --states normal                  # 예열. 결과는 버린다
python3 perf/db-outage/measure.py --label warmup --states stop --modes single
python3 perf/db-outage/measure.py --label after    # 약 3분. 상한을 넣기 전(before)에는 약 15분
docker compose -p simply-slides-drill down -v      # 정리. 이 프로젝트의 볼륨만 지운다
```

결과는 `results/{label}.json`에 회차마다 저장한다. `before.json`의 `stop` `inflight`는 멈추는 사이에 실패한 요청을 세지 않던 때의 값이라, 스크립트를 고쳐 다시 잰 `before-inflight-stop.json`을 쓴다. `after.json`은 지금 값(커넥션 대기 3초), `after-2s.json`은 처음 정했던 2초로 잰 값이다. `server-`로 시작하는 파일은 운영과 같은 사양의 임시 서버에서 쟀다. `server-after.json`은 2초일 때의 값이고, 2초와 3초의 비교는 `server-timeout-2s-vs-3s.json`에 있다.

전체 테스트(`./gradlew build`)와 함께 띄워 두지 않는다. MySQL 컨테이너가 많아지면 Docker VM의 비동기 I/O 한도를 넘겨 새 MySQL이 뜨지 않는다.
