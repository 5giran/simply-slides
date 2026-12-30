# Simply Slides

[![CI](https://github.com/5giran/simply-slides/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/5giran/simply-slides/actions/workflows/ci.yml?query=branch%3Amain)

휴대폰으로 빠르게 직접 만드는 발표자료. 발표를 잘하는 사람의 구성 원칙(한 페이지에 하나의 강조)을 서비스 규칙으로 강제한다.

시작하는 창구는 둘이다. **직접 만들기**는 빈 덱에서 한 장씩 만들고, **메모로 시작하기**는 써 둔 메모를 붙여 넣어 초안을 받는다. 내용은 사용자가 쓰고 AI는 구성만 한다. 메모를 슬라이드로 나누고, 레이아웃을 고르고, 장마다 강조할 문장이나 숫자를 정하고, 문장을 줄인다.

**[서비스 열기](https://slides.5giran.com)** · **[예시 덱 보기](https://slides.5giran.com/p/MaW4mlDqFFwPIvZcrkcw0800COKKTZfj647P1uhwzuA)** · **[메모로 만든 초안 보기](https://slides.5giran.com/p/x-Bn09baM2p6VTi_LHQ-eq335xZPk12xgyp-Hh25Ytc)**

<p>
  <img src="docs/images/overview.png" width="187" alt="전체보기: 예시 덱의 슬라이드 여덟 장">
  <img src="docs/images/edit.png" width="187" alt="편집: 사진+글 레이아웃. 문장에서 '메시지'만 강조했고, 아래의 강조 버튼이 그 글자를 보여 준다">
  <img src="docs/images/emphasis.png" width="187" alt="강조 고르기: 단어를 누르고 파란 손잡이 둘로 범위를 맞춘다">
  <img src="docs/images/stock.jpg" width="187" alt="무료 소재: Pixabay 검색 결과">
</p>
<p>
  <img src="docs/images/home.png" width="250" alt="홈: 아래에 두 창구, 새 발표자료와 메모로 시작하기">
  <img src="docs/images/memo.png" width="250" alt="메모로 시작하기: 직접 쓴 메모 세 문장을 붙여 넣는다">
  <img src="docs/images/memo-draft.png" width="250" alt="초안: 메모의 세 문장이 한 장씩 됐다. 제목은 AI가 골랐고 표지는 서비스가 붙였다">
</p>

위 세 장은 메모로 시작하기다. 차례로 홈의 두 창구, 붙여 넣은 메모 세 문장, 그 메모로 운영 서버에서 만든 초안이다(고치지 않은 LLM의 출력 그대로다).

<p>
  <img src="docs/images/play.png" width="760" alt="재생: 휴대폰을 가로로 돌리면 슬라이드가 꽉 찬다">
</p>

## 무엇이 다른가

- **한 장에 강조는 하나다.** 레이아웃 8종 가운데 하나를 고르고, 한 문장과 사진+글 장에서는 강조할 글자를 만든 사람이 고른다. 단어를 누르고 손잡이로 한 글자까지 맞춘다. 두 곳을 강조할 수는 없다. 요소를 자유롭게 배치하는 기능은 없다.
- **규칙은 서버가 지킨다.** 규칙을 어긴 슬라이드는 API가 400과 이유를 돌려준다. 화면의 검사는 안내일 뿐이다. AI가 만든 초안도 같은 검사를 통과해야 저장된다.
- **시작하는 창구가 둘이다.** [새 발표자료]는 빈 덱에서 직접 만들고, [메모로 시작하기]는 써 둔 메모를 붙여 넣어 초안으로 시작한다. 초안은 내려받는 파일이 아니라 덱이다. 열린 뒤에는 다른 덱과 똑같이 휴대폰에서 고치고, 재생하고, 링크로 공유한다.
- **AI는 내용을 만들지 않고 구성만 한다.** 메모를 슬라이드로 나누고, 레이아웃을 고르고, 장마다 강조할 문장이나 숫자를 정하고, 문장을 줄인다. 그 안에서 칠할 글자는 만든 사람이 고른다. 주제 한 줄로 내용을 써 주는 범용 AI 도구와 달리 문장이 쓴 사람의 메모에서 온다. 다만 서버가 보장하는 것은 모양까지다. 줄인 문장이 메모와 맞는지, 빠진 것이 없는지는 만든 사람이 편집 화면에서 본다. 그래서 초안이라고 부른다([실제 LLM으로 확인한 것과 남은 것](docs/verification.md#메모-초안-실제-llm-74)). 한 문장과 사진+글 슬라이드에서는 글을 줄이거나 두 장으로 나누자는 제안도 받을 수 있다. 받아들이기 전에는 아무것도 바뀌지 않는다.
- **사진은 메시지를 받치는 재료다.** 올린 사진은 서버가 WebP로 줄이고, 무료 소재(Pixabay)를 검색해 바로 넣는다.
- **로그인이 없다.** 덱을 만들면 편집 링크와 공유 링크가 생긴다. 링크가 곧 권한이고, 서버는 토큰의 해시만 저장한다. 그래서 다른 기기에서는 공유 링크를 되살리지 않고 편집 링크로 새로 만든다(예전 공유 링크는 끊긴다).
- **만든 그대로 보여 준다.** 편집, 재생, 공유 보기, PDF가 같은 그리기 모듈 하나를 쓴다. 테마(흰 바탕, 검은 바탕)를 바꾸면 네 곳이 함께 바뀐다.

제품 규칙 전체는 [docs/spec.md](docs/spec.md)에 있다.

## 기술적으로 푼 문제

메모리 4GB 서버 한 대에서 돌린다. 비싼 작업마다 상한을 두고, 두기 전과 후를 쟀다. 측정 조건과 전체 수치는 [docs/performance.md](docs/performance.md)에 있다.

| 문제 | 결정 | 결과 | 자&NoBreak;세&NoBreak;히 |
|---|---|---|---|
| 큰 사진이 한꺼번에 오면 메모리가 바닥난다 (48MP JPEG 20장 + 압축 폭탄 PNG 1장, 힙 512m) | 디코딩 전에 픽셀 수를 검사한다. 동시 실행 2·대기열 50·타임아웃 30초, 디코딩 메모리 예산 64MB | `OutOfMemoryError` 19\~20건 → 0건. 끝까지 처리된 사진 1\~2장 → 20장. 압축 폭탄은 디코딩 전에 거부 | [측정 3](docs/performance.md#3-큰-이미지-동시-처리-메모리와-안정성) · [결정](docs/decisions/image.md#이미지-처리-상한-안에서만-돈다-9) |
| 덱 조회의 쿼리 수가 슬라이드 수를 따라 는다 | 이미지를 덱 기준으로 한 번에 읽는다. 테스트가 쿼리 수를 고정한다 | 슬라이드 100장짜리 덱의 공유 조회 112 → 3, 편집 조회 58 → 3 | [측정 4](docs/performance.md#4-덱-조회-쿼리-수-n1) |
| 바뀌지 않은 덱도 열 때마다 전부 읽는다 | 덱 버전과 이미지의 마지막 변경 시각으로 ETag를 만들고 304로 답한다 | 쿼리 3 → 1, 응답 본문 17,611바이트 → 0바이트 | [측정 5](docs/performance.md#5-공유-조회-etag304) · [결정](docs/decisions/deck.md#공유-조회-etag로-다시-읽기를-줄인다-11) |
| 외부 API(Pixabay)의 한도가 1분 100회다 | 검색 결과를 Redis에 24시간 둔다. 캐시에 없는 같은 검색이 동시에 오면 한 번만 부른다 | 30명이 2분 동안 검색할 때 호출 2,730 → 70(캐시) → 50(합치기). 같은 검색어 동시 50개의 호출 50 → 1 | [측정 7](docs/performance.md#7-소재-검색-캐시) · [결정](docs/decisions/stock.md#무료-소재-검색-같은-검색이-몰리면-pixabay는-한-번만-부른다-18) |
| PDF 렌더링(헤드리스 크롬)이 가장 비싸다 | Gotenberg를 다른 컨테이너에 두고 메모리 상한 1g를 건다. 동시 렌더링 1, 대기 5, 넘치면 503 | 동시 3개면 메모리가 927MiB(상한의 90%), 1개면 441\~459MiB. 만드는 동안 덱 조회 p95는 14\~16ms(쉬는 동안 17ms) | [측정 8](docs/performance.md#8-pdf-생성) · [결정](docs/decisions/pdf.md#pdf-내보내기-가장-비싼-작업을-격리하고-상한을-둔다-14) |
| 외부 LLM은 느리고, 부를 때마다 돈이 들고, 답을 기다리는 요청이 스레드를 쥔다 | 동시에 LLM을 부르는 요청은 두 기능(메모 초안, 글 다듬기)을 합쳐 2개, 넘으면 줄을 세우지 않고 503. 요청 하나에 20초, 호출 2번까지. 하루 횟수는 기능마다 따로 센다. 초안은 IP당 5번, 전체 200번이고 다듬기는 IP당 20번, 전체 1,000번이다 | 초안 요청 300개가 한꺼번에 올 때(가짜 LLM이 10초 뒤에 답함) LLM 호출 300 → 2, 1초 넘게 걸린 덱 조회 4번 → 0번. 실제 LLM은 14번 모두 첫 호출에 검증을 통과했고 1.7\~8.8초에 답했다 | [측정 9](docs/performance.md#9-메모-초안-llm-호출의-상한) · [결정](docs/decisions/draft.md#호출에-건-상한) |
| 두 탭이 같은 덱을 고치면 나중 저장이 앞의 저장을 덮는다 | 덱 버전 하나를 조건부 UPDATE로 올린다(`If-Match`, 다르면 412) | 같은 버전의 순서 변경 둘을 동시에 보내기를 20번 되풀이해 매번 200 하나와 412 하나 | [결정](docs/decisions/deck.md#동시-수정-덱-버전-하나를-조건부-update로-올린다-7) |

이 밖의 결정(토큰, 순서 변경, 중복 사진, LLM 출력 검증과 실패 코드, 요청 횟수 제한, 보안 헤더, 배포와 백업)은 [docs/decisions/](docs/decisions)에 주제별로 있다. 결정마다 고른 이유와 감수한 단점을 적었다.

## 구조

```mermaid
flowchart LR
    U["브라우저 (휴대폰)"] --> CF["Cloudflare<br>DNS · 프록시 · HTTPS"]
    CF --> NG["Nginx :443"]
    subgraph S["Lightsail 4GB 한 대 · docker compose"]
        NG --> APP["Spring Boot 앱"]
        APP --> DB[("MySQL 8.4")]
        APP --> RD[("Redis<br>캐시 · 횟수 제한")]
        APP --> GT["Gotenberg<br>PDF 렌더링"]
    end
    APP --> R2[("Cloudflare R2<br>이미지 · PDF · 백업")]
    APP --> PX["Pixabay API"]
    APP --> LLM["OpenAI API<br>메모 초안, 글 다듬기"]
    U -. "사진은 R2에 직접 올린다" .-> R2
    GH["GitHub Actions"] --> GHCR["GHCR 이미지"]
    GHCR -. "서버가 1분마다 확인해 받아 간다" .-> S
```

- 컨테이너마다 메모리 상한이 있다(app 1g, Gotenberg 1g, MySQL 768m, Redis 128m, Nginx 64m). 크롬이 상한을 넘겨도 API 서버와 DB는 계속 응답한다.
- 사진 파일은 API 서버를 거치지 않는다. 브라우저가 업로드용 주소(presigned URL)를 받아 저장소에 직접 올린다.
- `main`에 머지되면 GitHub Actions가 테스트한 jar로 이미지를 만들어 올리고, 서버가 받아 간다. 헬스체크에 실패하면 직전 커밋으로 되돌린다.
- 매일 04:00에 MySQL을 덤프해 R2에 올린다. 30일 보관한다. 이 백업을 새 서버에 되살려 봤다. 인스턴스를 만들기 시작해 앱이 뜰 때까지 8분 52초였다(DNS 전환 제외, [복구 연습 기록](docs/operations.md#백업과-복구)).

운영 방법은 [docs/operations.md](docs/operations.md), 겪은 문제는 [docs/troubleshooting.md](docs/troubleshooting.md)에 있다.

## 스택

| 영역 | 쓰는 것 |
|---|---|
| 백엔드 | Java 25, Spring Boot 4.2, Spring Data JPA, Spring Security, Flyway |
| 저장 | MySQL 8.4, Redis, Cloudflare R2(로컬과 테스트는 MinIO) |
| PDF | Gotenberg(헤드리스 크롬) |
| LLM | Spring AI 2.1(OpenAI). 모델 ID는 설정값이고 기본값은 `gpt-6-luna` |
| 화면 | 프레임워크 없이 HTML + CSS + JS(ES 모듈). 빌드 단계 없음 |
| 테스트 | JUnit + Testcontainers(MySQL, Redis, MinIO, Gotenberg), 외부 API(Pixabay, OpenAI)는 가짜 HTTP 서버, 화면의 순수 함수는 `node --test` |
| 운영 | Docker compose, GitHub Actions, GHCR, Nginx, Cloudflare, AWS Lightsail, Actuator |

버전과 함께 빌드되는지 확인한 방법은 [docs/stack.md](docs/stack.md)에 있다.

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

외부 API 키(`PIXABAY_API_KEY`, `OPENAI_API_KEY`)는 비워 둬도 앱이 뜬다. 무료 소재, 메모로 시작하기, 글 다듬기만 지금은 쓸 수 없다고 답하고, 나머지 기능은 그대로다.

## 문서

| 문서 | 내용 |
|---|---|
| [spec.md](docs/spec.md) · [erd.md](docs/erd.md) · [api.md](docs/api.md) | 제품 규칙, 테이블, 엔드포인트와 에러 코드 |
| [acceptance.md](docs/acceptance.md) | 기능별 완료 조건. 테스트는 이 문장에서 만든다 |
| [decisions/](docs/decisions) | 설계 결정: 고른 것, 이유, 감수한 단점 |
| [perf-plan.md](docs/perf-plan.md) · [performance.md](docs/performance.md) | 성능 측정 계획과 결과(조건, 전후 수치, 남은 한계) |
| [verification.md](docs/verification.md) | 브라우저와 실제 외부 API로 손으로 확인한 기록 |
| [operations.md](docs/operations.md) · [troubleshooting.md](docs/troubleshooting.md) | 서버 준비, 배포와 되돌리기, 백업과 복구 / 겪은 문제와 해결 |
| [stack.md](docs/stack.md) | 확인한 버전 |
| [CLAUDE.md](CLAUDE.md) | 작업 규칙 |

문서마다 무엇이 있는지는 [docs/README.md](docs/README.md)에 있다.
