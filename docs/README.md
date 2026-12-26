# 문서 지도

저장소 첫 화면([README](../README.md))은 요약이고, 상세는 여기에 있다.

## 무엇을 만드나

| 문서 | 내용 |
|---|---|
| [spec.md](spec.md) | 범위(필수·확장·제외), 레이아웃 규칙, 이미지 파이프라인, PDF, 인증, 어뷰징 방어, 화면, 디자인 규칙 |
| [erd.md](erd.md) | 테이블, 유니크 키·인덱스, 관계 |
| [api.md](api.md) | 엔드포인트, 요청/응답 요약, 에러 코드 |
| [acceptance.md](acceptance.md) | 기능별 완료 조건과 상한값. 테스트는 이 문장에서 만든다 |

## 왜 이렇게 만들었나

결정마다 고른 것, 이유, 감수한 단점을 적는다.

| 문서 | 내용 |
|---|---|
| [decisions/foundation.md](decisions/foundation.md) | Flyway, 실제 컨테이너로 하는 테스트, 에러 응답 형식 |
| [decisions/deck.md](decisions/deck.md) | 토큰이 곧 권한, 동시 수정, 순서 변경, 슬라이드 내용과 규칙, 공유 조회 ETag |
| [decisions/image.md](decisions/image.md) | WebP 인코딩, 업로드, 버킷, 처리 상한과 디코딩 예산, 중복 처리, 삭제, 정리 |
| [decisions/stock.md](decisions/stock.md) | Pixabay 검색의 상한과 캐시, 동시 요청 합치기, 가져오기 |
| [decisions/url-import.md](decisions/url-import.md) | URL로 이미지 가져오기: 내부망 공격(SSRF) 방어, 검사한 IP로만 연결, 내려받기의 상한과 대기열, 테스트 방법 |
| [decisions/draft.md](decisions/draft.md) | 메모로 시작하기: AI의 역할과 한계, LLM 출력 검증, 호출 상한(동시 실행·시간·하루 횟수), 실패 코드, 연결 |
| [decisions/polish.md](decisions/polish.md) | 글 다듬기: 제안만 돌려주는 API, 서버가 검사하는 것과 못 하는 것, 두 LLM 기능이 함께 쓰는 상한과 따로 세는 횟수 |
| [decisions/pdf.md](decisions/pdf.md) | 렌더링 격리와 상한, 렌더링 토큰, 빈 PDF 막기, 파일 보관 |
| [decisions/security.md](decisions/security.md) | 요청 횟수 제한, 보안 헤더 |
| [decisions/frontend.md](decisions/frontend.md) | 그리기 모듈, 수정 요청 줄 세우기, 이미지·무료 소재·레이아웃·PDF 화면, 화면 테스트 |
| [decisions/infra.md](decisions/infra.md) | compose, 컨테이너별 메모리 상한, CI, 배포, Cloudflare, actuator, Redis·MySQL, 스왑, 백업 |

## 재고 확인한 것

| 문서 | 내용 |
|---|---|
| [perf-plan.md](perf-plan.md) | 성능 측정 대상과 조건 |
| [performance.md](performance.md) | 측정 결과: 무엇을 바꿨나, 조건, 전후 수치, 해석과 남은 한계. 수치의 원본은 이 문서 하나다 |
| [verification.md](verification.md) | 브라우저와 실제 외부 API로 손으로 확인한 기록 |

## 운영

| 문서 | 내용 |
|---|---|
| [operations.md](operations.md) | 서버 준비, 저장소 준비, 배포와 되돌리기, 방화벽, 백업과 복구 |
| [troubleshooting.md](troubleshooting.md) | 호환성 문제, 배포·운영 중 겪은 문제와 해결 |
| [stack.md](stack.md) | 확인한 버전과 확인 방법 |

## 일하는 방식

| 문서 | 내용 |
|---|---|
| [CLAUDE.md](../CLAUDE.md) | 작업 규칙 |
| [ai-workflow.md](ai-workflow.md) | AI 코딩 도구에 맡긴 것과 직접 판단한 것 |
