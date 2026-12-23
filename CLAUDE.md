# CLAUDE.md

## 프로젝트 개요
- 한 문장 정의: 휴대폰으로 빠르게 직접 만드는 발표자료.
- 차별점: 발표를 잘하는 사람의 구성 원칙(한 페이지에 하나의 강조, 발표를 위한 구성)을 서비스 규칙으로 강제한다. 이미지는 메시지를 받치는 재료다.

## 명세 (작업 전에 해당 문서를 읽는다)
| 문서 | 내용 |
|---|---|
| [docs/spec.md](docs/spec.md) | 범위(필수·확장·제외), 레이아웃 규칙, 이미지 파이프라인, PDF, 인증, 어뷰징 방어, 화면, 디자인 규칙 |
| [docs/erd.md](docs/erd.md) | 테이블, 유니크 키·인덱스, 관계 |
| [docs/api.md](docs/api.md) | 엔드포인트, 요청/응답 요약, 에러 코드 |
| [docs/acceptance.md](docs/acceptance.md) | 기능별 완료 조건과 상한값. 테스트는 여기 문장에서 만든다 |
| [docs/perf-plan.md](docs/perf-plan.md) | 성능 측정 대상과 조건 |

## 기록 (작업하면서 남긴다. README에는 요약과 링크만 둔다)
| 문서 | 내용 |
|---|---|
| [docs/decisions/](docs/decisions) | 설계 결정: 고른 것, 이유, 감수한 단점. 주제별 문서(공통 뼈대, 덱, 이미지, 무료 소재, PDF, 보안, 화면, 인프라) |
| [docs/performance.md](docs/performance.md) | 성능 측정 결과: 무엇을 바꿨나, 조건, 전후 수치, 해석과 남은 한계. 수치의 원본은 이 문서 하나다 |
| [docs/verification.md](docs/verification.md) | 브라우저와 실제 외부 API로 손으로 확인한 기록 |
| [docs/operations.md](docs/operations.md) · [docs/troubleshooting.md](docs/troubleshooting.md) | 운영 방법 / 호환성·배포·운영 중 겪은 문제와 해결 |
| [docs/ai-workflow.md](docs/ai-workflow.md) | AI 코딩 도구에 맡긴 것과 직접 판단한 것 |

## 고정 스택 (별도 언급 없으면 항상 이것으로, 다른 스택 제안 금지)
- Java 25 (LTS), Spring Boot 4.x — start.spring.io 최신 안정판 확인, 첫 설정 때 전체 의존성 호환성 빌드 확인
- Gradle (Kotlin DSL), Spring Data JPA, MySQL 8.4 LTS (`mysql:8.4` 고정)
- Flyway (`flyway-mysql` 포함), Spring Security
- Redis(캐시, 요청 횟수 제한), S3 호환 스토리지(Cloudflare R2, 로컬·테스트는 MinIO), Gotenberg(PDF 렌더링 컨테이너)
- LLM 연결: Spring AI(OpenAI), 모델 ID는 설정값. 로컬·테스트·부하 측정은 가짜 서버
- 테스트: JUnit 5 + Testcontainers (MySQL, Redis, MinIO, Gotenberg)
- 운영: Docker / docker compose, GitHub Actions(빌드·테스트·배포, 이미지는 GHCR), AWS Lightsail 4GB(서울) 1대, Nginx(리버스 프록시·HTTPS), Cloudflare(DNS·프록시), Actuator
- 프론트: 프레임워크 없이 HTML + CSS + JS(ES 모듈), 빌드 단계 없음, Spring 정적 리소스로 배포

## 항상 지킬 규칙
- 레이아웃 규칙 위반은 서버가 400과 이유를 반환한다. 화면 검증은 안내용이고 최종 판단은 서버가 한다.
- 토큰(편집·공유)은 원문을 저장하지 않고 해시만 저장한다. 편집 토큰은 URL 경로나 로그에 남기지 않는다.
- 슬라이드 글자는 항상 텍스트로 다룬다(HTML로 해석하지 않는다).
- 비싼 작업(이미지 처리, PDF 렌더링, 외부 호출)은 동시 실행 수·대기열·타임아웃 상한 없이 만들지 않는다.
- 덱 조회는 슬라이드 수와 무관하게 쿼리 수가 일정해야 한다(N+1 금지).
- 외부 API(Pixabay, LLM)는 테스트·부하 측정에서 가짜 서버로 대신한다.
- 화면과 디자인은 docs/spec.md의 화면·디자인 규칙을 따른다. AI가 임의로 디자인을 정하지 않는다.

## 작업 원칙
- 핵심 기능 우선. 범위가 커지면 먼저 알리고 줄인다.
- 과한 추상화·패턴 금지(구현체가 1개면 인터페이스를 만들지 않는다).
- 기능 하나씩 작게 진행한다: 명세 확인 → acceptance 문장으로 테스트 → 구현 → docs/decisions/에 설계 결정 기록.
- 성능 개선이 걸린 기능은 개선 전 수치를 기능을 만든 직후에 잰다(docs/perf-plan.md).
- 명세와 다른 결정을 하게 되면 먼저 알리고, 해당 docs/ 문서를 고친 뒤 진행한다.
- 남길 것과 남길 곳(위 "기록" 표): 설계 결정(왜 이 인덱스/트랜잭션/구조인지), 성능 측정 전후 수치, 배포·운영 중 겪은 문제와 해결, AI 코딩 도구 활용 내용.
- README는 서비스 소개다. 상세를 README에 쓰지 않는다. README에 수치를 옮길 때는 docs/performance.md의 값 그대로 쓰고 링크한다.
- 공통 뼈대(공통 예외 처리, 응답 포맷, Docker, CI/CD)는 이후 프로젝트에서 재사용할 수 있게 만든다.

## GitHub 작업 흐름
- GitHub Flow: `main` + 짧게 쓰는 기능 브랜치 `{접두어}/{issue 번호}-{짧은 이름}` (예: `feat/4-deck-token`). `main`은 보호 규칙으로 PR을 거쳐야만 바뀐다.
- 함께 정해야 하는 Issue는 PR 하나로 묶고, PR 본문에 `Closes #a, Closes #b`로 함께 닫는다. 큰 PR은 Issue 단위 커밋으로 나눠 커밋 순서대로 읽히게 한다. 큰 기능은 Epic Issue 아래 sub-issue로 단다. Issue의 완료 조건은 docs/acceptance.md 문장을 쓴다.
- PR 본문은 템플릿을 채운다. PR 본문이 squash 커밋 메시지가 되므로 안내 주석은 지운다.
- Squash merge만 쓴다. PR 제목이 `main`의 커밋 메시지가 되므로 아래 커밋 규칙 형식으로 쓴다.

## 커밋
- 커밋과 푸시는 사용자가 요청할 때만 한다. 커밋 작성자: Giran Oh.
- 메시지는 `접두어: 한국어 요약` 형식. (예: `feat: 슬라이드 레이아웃 검증`)
  - feat: 새 기능 / fix: 버그 수정 / docs: 문서 / chore: 설정·빌드·의존성·Docker·CI / test: 테스트 / refactor: 동작 변경 없는 구조 개선
  - perf: 성능 개선 — 개선 전후 수치를 커밋 본문에 남긴다
- 커밋 하나에는 한 가지 변경만 담는다. 테스트가 깨진 상태로는 커밋하지 않는다.
