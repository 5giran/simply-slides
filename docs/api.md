# API

엔드포인트, 요청/응답 요약, 에러 코드. 필드 이름과 DTO는 구현 단계에서 정한다. 규칙의 배경은 [spec.md](spec.md), 테이블은 [erd.md](erd.md).

## 공통 규칙

### 인증
- 편집 요청은 `Authorization: Bearer {editToken}` 헤더로 보낸다.
- 편집 API는 `/api/deck/...`(단수)이다. 토큰 하나가 덱 하나의 권한이라서, 토큰이 곧 "어떤 덱인지"를 정한다.
  - 왜: `/users/me`처럼 "현재 권한의 대상"을 가리키는 방식이다. 경로에 덱 ID를 넣으면 ID와 토큰이 서로 다른 덱을 가리키는 경우를 따로 검사해야 한다.
- 공유 조회는 경로의 공유 토큰으로 인증한다. 헤더가 필요 없다.

### 응답 형식
- 성공: 리소스 JSON을 그대로 반환한다(감싸는 봉투 없음).
- 에러: RFC 9457 Problem Details(`application/problem+json`)에 `code` 필드를 더한다.
  ```json
  { "title": "Bad Request", "status": 400,
    "code": "LAYOUT_RULE_VIOLATION", "detail": "사진+글 레이아웃은 글이 필요합니다.",
    "violations": [ { "field": "...", "reason": "REQUIRED" } ] }
  ```
  - `type`은 보내지 않는다. RFC 9457은 `type`이 없으면 `about:blank`(HTTP 상태 코드 말고 더 할 말이 없다는 뜻)로 본다.
  - `code`는 아래 에러 코드 표에 있는 경우에만 붙는다. 프레임워크가 만드는 405·406 같은 에러는 `code` 없이 표준 형식만 내려간다. 화면은 `code`가 없으면 HTTP 상태로 처리한다.
  - 왜: 성공 여부는 HTTP 상태 코드가 이미 말해준다. 에러 형식은 표준을 따르고(Spring 기본 지원), 화면이 분기할 수 있게 고정된 `code`를 둔다.

### 동시 수정 (낙관적 락)
- 덱이나 슬라이드를 바꾸는 요청은 `If-Match: "{덱 버전}"`을 보낸다. 성공하면 새 버전을 `ETag`로 돌려준다.
- 버전이 다르면 412. 헤더가 없으면 428.
- 왜: 같은 덱을 두 기기나 두 탭에서 고칠 때 나중 저장이 앞의 저장을 조용히 덮어쓰지 않게 한다. 락을 잡고 기다리게 하는 대신 충돌을 알리고 다시 읽게 한다. 편집자가 한 명인 서비스라 충돌이 드물기 때문이다.

### 요청 횟수 제한
- 대상: 덱 생성, 업로드 URL 발급, Pexels 가져오기, 소재 검색, PDF 요청. IP 기준.
- 넘으면 429와 `Retry-After`.

## 엔드포인트

### 덱

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| POST | `/api/decks` | 덱 제목, 앞표지 제목 | 201. 덱 전체 + 편집 토큰 + 공유 토큰 | 토큰 원문은 이때 한 번만 내려간다. 앞·뒤표지가 함께 생긴다. 횟수 제한 |
| GET | `/api/deck` | — | 200. 덱 + 슬라이드 전부 + 이 덱의 이미지 전부(상태 포함), `ETag: "{덱 버전}"` | 편집 화면용. 쿼리 수 고정. 이 ETag를 다음 수정 요청의 If-Match로 쓴다 |
| PATCH | `/api/deck` | 덱 제목 | 200 | If-Match |
| DELETE | `/api/deck` | — | 204 | If-Match. 슬라이드·덱 이미지·PDF 작업 함께 삭제 |
| POST | `/api/deck/edit-token` | — | 200. 새 편집 토큰 | 예전 편집 토큰은 즉시 무효 |

### 슬라이드

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| POST | `/api/deck/slides` | 레이아웃, 내용, 넣을 자리(생략하면 뒷표지 앞) | 201. 슬라이드 | If-Match. 레이아웃 검증 |
| PUT | `/api/deck/slides/{slideId}` | 레이아웃, 내용 | 200. 슬라이드 | If-Match. 레이아웃 변경도 이 요청으로 한다 |
| DELETE | `/api/deck/slides/{slideId}` | — | 204 | If-Match. 표지는 삭제 불가 |
| PUT | `/api/deck/slides/{slideId}/position` | 새 자리(N) | 200. 슬라이드 순서 목록 | If-Match. 표지 자리 불가 |

- 내용 전체를 바꾸는 PUT을 쓴다(부분 수정 PATCH가 아님).
  - 왜: 레이아웃 규칙은 슬라이드 전체를 보고 검증해야 한다. 부분 수정을 받으면 "합친 결과"를 다시 만들어 검증해야 해서 복잡해진다.
- 순서 변경을 별도 경로로 둔다.
  - 왜: 내용 수정과 순서 변경은 검증 규칙과 영향 범위(한 장 vs 여러 장)가 다르다.

### 이미지

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| POST | `/api/deck/images/uploads` | 파일 형식, 크기 | 201. 덱 이미지 ID, presigned 업로드 URL, 만료 시각 | 상태 UPLOADING. 형식·크기·덱당 이미지 수 검사. 횟수 제한 |
| POST | `/api/deck/images/{imageId}/complete` | — | 202. 상태 PROCESSING | 업로드 완료 알림. 대기열이 차면 503 |
| POST | `/api/deck/images/pexels` | Pexels 사진 ID | 202. 덱 이미지 ID, 상태 PROCESSING | 서버가 Pexels 이미지 서버에서 내려받는다. 횟수 제한 |
| POST | `/api/deck/images/url` | 이미지 주소 | 202. 덱 이미지 ID, 상태 PROCESSING | 확장 기능. SSRF 검사 |
| GET | `/api/deck/images` | — | 200. 이 덱의 이미지 목록(상태, 크기별 주소, 가로세로, 대표 색, 출처) | "이미 쓴 이미지" 목록 |
| GET | `/api/deck/images/{imageId}` | — | 200. 이미지 하나의 상태 | 처리 완료를 기다릴 때 주기적으로 조회 |

- 업로드는 2단계다(URL 발급 → 스토리지에 직접 업로드 → 완료 알림).
  - 왜: 파일 바이트가 API 서버를 거치지 않는다.
- 같은 덱에 같은 사진을 다시 올리면 새 덱 이미지는 먼저 있던 덱 이미지로 합쳐진다. 새 ID로 조회하면 먼저 있던 이미지가 오고, 응답의 ID가 요청한 ID와 다르다. 클라이언트는 응답의 ID를 쓴다.
  - 왜: "이 덱에서 쓴 이미지" 목록에 같은 사진이 한 번만 나온다([erd.md](erd.md) `UNIQUE(deck_id, image_file_id)`).
- 처리 완료는 클라이언트가 상태를 주기적으로 조회해서 안다.
  - 왜: 처리 시간이 몇 초 수준이라 SSE나 웹소켓 연결을 유지할 만큼 길지 않다.

### 무료 소재 검색

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| GET | `/api/stock-photos?query=&page=` | 검색어, 페이지 | 200. 사진 목록(미리보기 주소, 가로세로, 작가 이름, 작가·Pexels 링크) | 편집 토큰 필요. 캐시. 실패·한도 초과 시 빈 목록 |

- 편집 토큰을 요구한다.
  - 왜: 아무나 우리 서버를 Pexels 무료 프록시로 쓰면 한도가 바닥난다.

### PDF

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| POST | `/api/deck/pdf` | — | 202. 작업 ID, 상태 / 같은 버전이 이미 READY면 200 + 다운로드 주소 | 처리 중 이미지가 있으면 409. 대기열이 차면 503. 횟수 제한 |
| GET | `/api/deck/pdf/{jobId}` | — | 200. 상태(QUEUED / RENDERING / READY / FAILED), READY면 다운로드 주소 | |

### 공유 조회 (읽기 전용)

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| GET | `/api/p/{shareToken}` | `If-None-Match`(선택) | 200. 덱 + 슬라이드 전부 + 이미지(크기별 주소, 가로세로, 대표 색, 출처), `ETag` / 바뀌지 않았으면 304 | 쿼리 수 고정 |

- ETag는 덱 버전과 덱 이미지의 마지막 상태 변경 시각으로 만든다.
  - 왜: 슬라이드를 읽기 전에 덱 1건과 가벼운 집계 1번으로 304를 판단할 수 있다. 바뀌지 않았으면 본문을 만들지도 보내지도 않는다.
- 응답에 편집 토큰이나 편집 전용 정보는 들어가지 않는다.

### PDF 인쇄용 조회 (Gotenberg 전용)

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| GET | `/api/print` | `Authorization: Bearer {renderToken}` | 200. 공유 조회와 같은 내용(이미지는 1080 크기) | 렌더링 토큰은 PDF 작업이 만들고 Redis에 짧게 보관하며, 한 번 쓰면 사라진다 |

- 왜: 공유 토큰은 해시만 저장해서 서버가 공유 주소를 다시 만들 수 없다. 렌더링 전용 토큰을 따로 발급하면 PDF 작업 하나에만 유효한 권한을 줄 수 있다.

### 화면 경로 (정적 페이지)

| 경로 | 화면 |
|---|---|
| `/` | 홈(이 기기의 덱 목록) |
| `/e#{editToken}` | 편집 |
| `/p/{shareToken}` | 공유 보기(재생) |
| `/print#{renderToken}` | PDF 인쇄용 화면. Gotenberg가 내부망 주소로 연다. 렌더링 토큰이 있어야 데이터를 읽는다 |

### 운영

| 경로 | 공개 여부 |
|---|---|
| `/actuator/health` | 공개 |
| `/actuator/metrics`, `/actuator/prometheus` 등 | 외부 비공개(내부망 또는 관리용 포트) |

## 에러 코드

| HTTP | code | 언제 |
|---|---|---|
| 400 | `VALIDATION_FAILED` | 요청 형식이 틀림(필수 값 없음, 타입 오류) |
| 400 | `LAYOUT_RULE_VIOLATION` | 레이아웃 규칙 위반(필수 칸 누락, 목차 항목 수 등). `violations`에 칸별 이유 |
| 400 | `TEAM_MEMBER_LIMIT` | 구성원 페이지에 7명 이상 |
| 400 | `COVER_SLIDE_LOCKED` | 앞·뒤표지를 삭제하거나 옮기려 함, 또는 표지 자리로 옮기려 함 |
| 400 | `INVALID_IMAGE_REFERENCE` | 슬라이드 내용이 이 덱의 것이 아닌 이미지를 가리킴 |
| 400 | `INVALID_CROP` | 이미지 영역 좌표가 0~1 범위를 벗어남 |
| 400 | `DECK_LIMIT_EXCEEDED` | 덱당 슬라이드 수 또는 이미지 수 상한 초과 |
| 400 | `FILE_TOO_LARGE` | 업로드하려는 파일이 크기 상한을 넘음 |
| 401 | `INVALID_TOKEN` | 편집 토큰이 없거나 맞지 않음 |
| 404 | `NOT_FOUND` | 슬라이드·이미지·PDF 작업·공유 토큰을 찾을 수 없음 |
| 409 | `IMAGES_PROCESSING` | 처리 중인 이미지가 있어 PDF를 만들 수 없음 |
| 409 | `UPLOAD_NOT_FOUND` | 완료 알림을 받았는데 스토리지에 파일이 없음 |
| 412 | `VERSION_CONFLICT` | If-Match의 덱 버전이 현재와 다름. 다시 읽고 재시도 |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | 허용하지 않는 파일 형식(JPEG, PNG, WebP 외) |
| 428 | `PRECONDITION_REQUIRED` | 수정 요청에 If-Match가 없음 |
| 429 | `RATE_LIMITED` | IP별 요청 횟수 초과. `Retry-After` |
| 500 | `INTERNAL_ERROR` | 서버가 예상하지 못한 오류. 원인은 응답에 넣지 않고 서버 로그에만 남긴다 |
| 503 | `QUEUE_FULL` | 이미지 처리 또는 PDF 대기열이 가득 참. `Retry-After` |

- 공유 토큰이 틀리면 401이 아니라 404다.
  - 왜: 공유 링크는 "있거나 없거나"다. 권한 오류로 응답하면 토큰 형식이 맞는지 같은 힌트를 줄 수 있다.

### 이미지 실패 이유 (HTTP 에러가 아니라 이미지 상태 FAILED의 이유)

| 이유 | 뜻 |
|---|---|
| `PIXEL_LIMIT_EXCEEDED` | 헤더의 픽셀 수가 상한 초과(디코딩하지 않고 거부) |
| `UNSUPPORTED_FORMAT` | 실제 파일 형식(매직 바이트)이 허용 형식이 아님 |
| `DECODE_FAILED` | 손상된 파일 |
| `DOWNLOAD_FAILED` | Pexels나 URL에서 내려받기 실패, 시간 초과, 크기 초과 |
| `BLOCKED_ADDRESS` | URL 가져오기에서 내부·사설 주소로 판명(확장) |
| `PROCESSING_TIMEOUT` | 처리 시간 초과 |
