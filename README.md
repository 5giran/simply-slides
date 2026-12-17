# Simply Slides

휴대폰으로 빠르게 직접 만드는 발표자료. 발표를 잘하는 사람의 구성 원칙(한 페이지에 하나의 강조)을 서비스 규칙으로 강제한다.

- 기획 문서: [제품 규칙](docs/spec.md) · [ERD](docs/erd.md) · [API](docs/api.md) · [완료 조건](docs/acceptance.md) · [성능 측정 계획](docs/perf-plan.md)
- 작업 규칙: [CLAUDE.md](CLAUDE.md)

## 실행과 테스트

필요한 것: JDK 25, Docker, Node.js 20 이상(화면 쪽 순수 함수 테스트에만 쓴다. 앱 실행과 Docker 이미지에는 필요 없다).

```bash
./gradlew build      # 컴파일 + 테스트 (Testcontainers가 MySQL, Redis, MinIO, Gotenberg를 띄운다. 화면 테스트는 node --test)
./gradlew bootTestRun # 같은 컨테이너를 띄운 채 로컬에서 앱 실행
```

처음 실행할 때는 이미지를 내려받느라 3분쯤 걸린다.

앱까지 컨테이너로 한꺼번에 띄우려면 docker compose를 쓴다(JDK 없이 Docker만 있으면 된다).

```bash
cp .env.example .env            # 비밀번호와 메모리 상한. 서버에서는 값을 바꾼다
docker compose up -d --wait     # 앱, MySQL, Redis, MinIO, Gotenberg가 모두 준비될 때까지 기다린다
curl localhost:8080/actuator/health
docker compose down             # 데이터(volume)는 남는다. 지우려면 down -v
```

이미지 저장소는 로컬에서 MinIO다. 브라우저가 MinIO에 파일을 직접 올리므로 MinIO 포트(9000)를 이 컴퓨터에서만 접속되게 연다(`127.0.0.1`). 버킷은 앱이 시작할 때 만든다(`STORAGE_CREATE_BUCKETS=true`, 로컬 전용).

`.env`의 MySQL 비밀번호는 volume을 처음 만들 때만 적용된다. 나중에 바꾸려면 `docker compose down -v`로 volume을 지우고 다시 띄운다.

## 운영과 기록

- [운영 서버](docs/operations.md): 서버 준비, 배포와 되돌리기, 방화벽, 백업과 복구
- [확인한 버전](docs/stack.md)
- [문제와 해결](docs/troubleshooting.md): 호환성 문제, 배포·운영 중 겪은 문제
- [설계 결정](docs/decisions): 공통 뼈대, 덱과 슬라이드, 이미지, 무료 소재, PDF, 요청 횟수 제한과 보안 헤더, 화면, 컨테이너·CI·배포·서버
- [성능 측정](docs/performance.md)
- [손으로 확인한 기록](docs/verification.md)
- [AI 코딩 도구 활용](docs/ai-workflow.md)
