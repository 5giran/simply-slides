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
- 덱이나 슬라이드를 바꾸는 요청과 덱 이미지를 지우는 요청은 `If-Match: "{덱 버전}"`을 보낸다. 성공하면 새 버전을 `ETag`로 돌려준다. CDN이 응답을 압축하면서 약한 표시를 붙인 값(`W/"{덱 버전}"`)도 같은 버전으로 읽는다.
- 버전이 다르면 412. 헤더가 없으면 428.
- 왜: 같은 덱을 두 기기나 두 탭에서 고칠 때 나중 저장이 앞의 저장을 조용히 덮어쓰지 않게 한다. 락을 잡고 기다리게 하는 대신 충돌을 알리고 다시 읽게 한다. 편집자가 한 명인 서비스라 충돌이 드물기 때문이다.

### 요청 횟수 제한
- 대상: 덱 생성, 업로드 URL 발급, 소재 가져오기, 소재 검색, PDF 요청. IP 기준.
- 넘으면 429와 `Retry-After`. 값은 이번 구간(1분)이 끝날 때까지 남은 초다.
- 거절된 요청(400, 409 등)도 한 번으로 센다. 편집 토큰이 틀린 요청(401)은 세지 않는다.
- IPv6는 앞 64비트가 같은 주소를 한 IP로 센다.
- URL로 가져오기(`POST /api/deck/images/url`)도 대상이다. IP 하나에 1분 10번.
- 메모 초안(`POST /api/decks/draft`)은 이 1분 구간이 아니라 하루 횟수로 센다. 하루는 한국 시간 자정에 바뀐다.
  - IP 하나에 하루 5번. 넘으면 429 `RATE_LIMITED`.
  - 서비스 전체 하루 200번. 넘으면 503 `DRAFT_DAILY_LIMIT`.
  - 두 경우 모두 `Retry-After`는 다음 날이 될 때까지 남은 초다.
  - 세는 요청은 LLM을 부르게 된 요청이다. 형식이 틀린 요청(400)과 자리가 없어 거절된 요청(503 `QUEUE_FULL`)은 세지 않는다. IP 횟수를 넘긴 요청은 서비스 전체 횟수에 들어가지 않는다.
- 글 다듬기(`POST /api/deck/slides/{slideId}/polish`)도 하루 횟수로 센다. 세는 방법은 메모 초안과 같고, 통은 따로다(메모 초안의 횟수와 서로 줄이지 않는다).
  - IP 하나에 하루 20번. 넘으면 429 `RATE_LIMITED`.
  - 서비스 전체 하루 1,000번. 넘으면 503 `POLISH_DAILY_LIMIT`.

## 엔드포인트

### 덱

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| POST | `/api/decks` | 덱 제목, 앞표지 제목 | 201. 덱 전체 + 편집 토큰 + 공유 토큰 | 토큰 원문은 이때 한 번만 내려간다. 앞·뒤표지가 함께 생긴다. 횟수 제한 |
| POST | `/api/decks/draft` | `{ "memo": "..." }` 메모 1\~3,000자 | 201. 덱 전체 + 편집 토큰 + 공유 토큰(`POST /api/decks`와 같은 모양) | 메모를 LLM으로 장으로 나눈 덱 초안. 앞·뒤표지 사이에 본문 1\~20장. 끝까지 기다리는 요청(최대 20초). 하루 횟수 제한 |
| GET | `/api/deck` | — | 200. 덱 + 슬라이드 전부 + 이 덱의 이미지 전부(상태 포함), `ETag: "{덱 버전}"` | 편집 화면용. 쿼리 수 고정. 이 ETag를 다음 수정 요청의 If-Match로 쓴다 |
| PATCH | `/api/deck` | 덱 제목, 테마(보낸 것만 바꾼다) | 200. 바꾼 값과 새 덱 버전 | If-Match |
| DELETE | `/api/deck` | — | 204 | If-Match. 슬라이드·덱 이미지·PDF 작업 함께 삭제 |
| POST | `/api/deck/edit-token` | — | 200. 새 편집 토큰 | 예전 편집 토큰은 즉시 무효 |
| POST | `/api/deck/share-token` | — | 200. 새 공유 토큰 `{ "shareToken": "..." }` | 예전 공유 토큰은 즉시 무효(조회하면 404). 덱 버전은 오르지 않아서 `If-Match`가 없다 |

- 메모 초안(`POST /api/decks/draft`)
  - 응답은 덱 만들기와 같다. 토큰 원문은 이때 한 번만 내려간다. 덱 제목과 앞표지 제목은 LLM이 메모에서 고른 같은 글자다. 본문 장의 레이아웃은 한 문장(`STATEMENT`), 큰 숫자(`BIG_NUMBER`), 목차(`AGENDA`)뿐이다.
  - 저장되는 장은 모두 `POST /api/deck/slides`와 같은 레이아웃 검증을 통과한 것이다. 통과하지 못하면 덱을 만들지 않는다(일부만 저장하지 않는다).
  - 메모는 저장하지 않는다.
  - 실패하는 경우. 어느 경우에도 덱은 생기지 않는다.

    | 언제 | 응답 | LLM 호출 |
    |---|---|---|
    | 메모가 비었거나 3,000자를 넘음 | 400 `VALIDATION_FAILED` | 0번 |
    | API 키가 없거나 하루 횟수를 셀 수 없음(Redis에 닿지 못함) | 503 `DRAFT_UNAVAILABLE`, `Retry-After` | 0번 |
    | 동시 실행 상한(2)만큼 이미 만들고 있음 | 503 `QUEUE_FULL`, `Retry-After` | 0번 |
    | 같은 IP가 하루 5번을 넘김 | 429 `RATE_LIMITED`, `Retry-After`(다음 날까지) | 0번 |
    | 서비스 전체가 하루 200번을 넘김 | 503 `DRAFT_DAILY_LIMIT`, `Retry-After`(다음 날까지) | 0번 |
    | LLM이 오류나 한도 초과로 답함, 연결하지 못함 | 503 `DRAFT_UNAVAILABLE`, `Retry-After` | 1\~2번 |
    | LLM이 시간 안에 답하지 않음(요청 전체 20초) | 503 `DRAFT_TIMEOUT`, `Retry-After` | 1\~2번 |
    | 출력이 규칙을 어겨 한 번 다시 요청했는데 또 어김 | 503 `DRAFT_INVALID` | 2번 |

  - 왜 실패를 넷으로 나누나: 화면이 할 말이 다르다. 오늘은 마감(`DRAFT_DAILY_LIMIT`), 지금은 쓸 수 없음(`DRAFT_UNAVAILABLE`), 오래 걸려서 그만둠(`DRAFT_TIMEOUT`), 이 메모로는 만들지 못함(`DRAFT_INVALID`). 붐빔과 내 횟수 초과는 이미 있는 코드(`QUEUE_FULL`, `RATE_LIMITED`)를 쓴다.
  - 왜 모두 503인가: 소재 가져오기(`STOCK_UNAVAILABLE`)와 같은 기준이다. 외부 서비스 때문에 지금 해 줄 수 없는 일은 503이고, 이유는 `code`가 말한다. 502·504는 앞단(Nginx, Cloudflare)이 "앱에 닿지 못함"을 알릴 때 쓰는 상태라, 앱이 같은 상태를 내면 둘을 구분하기 어렵다.

- 테마(`theme`)
  - 값은 `LIGHT`(흰 바탕, 기본)와 `DARK`(검은 바탕)다. 덱이 들어 있는 모든 응답에 있다: 덱 만들기와 메모 초안(`deck.theme`), 편집 조회, 공유 조회, 인쇄용 조회.
  - 바꾸기: `PATCH /api/deck`에 `{ "theme": "DARK" }`를 보낸다. 제목과 함께 보내도 된다(`{ "title": "...", "theme": "DARK" }`). 하나만 보내면 다른 하나는 그대로다. 응답은 보낸 값과 새 덱 버전이다(`{ "theme": "DARK", "version": 4 }`).
  - 목록에 없는 값은 400 `VALIDATION_FAILED`다. `violations`에 `{ "field": "theme", "reason": "UNKNOWN" }`이 있고 `detail`에 받는 값이 적혀 있다. 덱은 바뀌지 않고 버전도 오르지 않는다. 대소문자를 구분한다.
  - 제목과 테마가 둘 다 없으면 400 `VALIDATION_FAILED`다.
  - 테마를 바꾸면 덱 버전이 1 오른다. 공유 조회의 ETag가 바뀌고, PDF는 새 버전의 작업으로 다시 만든다.
  - 왜 경로를 따로 두지 않았나: 테마는 제목처럼 덱의 속성 하나다. 검증하는 범위와 바뀌는 범위가 덱 한 행으로 같아서, 덱의 부분 수정 요청 하나로 받는다. 순서 변경처럼 규칙과 범위가 다른 것만 경로를 나눴다.

### 슬라이드

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| POST | `/api/deck/slides` | 레이아웃, 내용, 넣을 자리(생략하면 뒷표지 앞) | 201. 슬라이드 | If-Match. 레이아웃 검증 |
| PUT | `/api/deck/slides/{slideId}` | 레이아웃, 내용 | 200. 슬라이드 | If-Match. 레이아웃 변경도 이 요청으로 한다 |
| DELETE | `/api/deck/slides/{slideId}` | — | 204 | If-Match. 표지는 삭제 불가 |
| PUT | `/api/deck/slides/{slideId}/position` | 새 자리(N) | 200. 슬라이드 순서 목록 | If-Match. 표지 자리 불가 |
| POST | `/api/deck/slides/{slideId}/polish` | — | 200. 서버가 읽은 글 + 제안(장 1\~2개) | 그 장의 글을 LLM으로 줄이거나 두 장으로 나눈 제안. 아무것도 저장하지 않는다(If-Match 없음, 덱 버전 그대로). 끝까지 기다리는 요청(최대 20초). 하루 횟수 제한 |

- 내용 전체를 바꾸는 PUT을 쓴다(부분 수정 PATCH가 아님).
  - 왜: 레이아웃 규칙은 슬라이드 전체를 보고 검증해야 한다. 부분 수정을 받으면 "합친 결과"를 다시 만들어 검증해야 해서 복잡해진다.
- 강조할 글자 범위: 한 문장(`STATEMENT`)과 사진+글(`PHOTO_TEXT`)의 내용에 선택 값 `emphasis`가 있다.

    ```json
    { "layout": "STATEMENT", "content": { "text": "메모에서 발표까지 10분", "emphasis": { "field": "text", "start": 5, "end": 9 } } }
    ```

  - `field`는 강조할 글 칸의 이름이다. 두 레이아웃 모두 `text`뿐이다.
  - `start` 이상 `end` 미만이다(`end`는 포함하지 않는다). 단위는 UTF-16이다. 왜: JS와 Java의 문자열 길이가 같은 단위라 화면과 서버가 바꿔 셀 일이 없다.
  - 없으면 글 전체가 강조다. 글 전체를 강조할 때는 보내지 않는다.
  - 어기면 400 `LAYOUT_RULE_VIOLATION`이다.

    | 어긴 것 | `violations` |
    |---|---|
    | 이 레이아웃의 글 칸이 아닌 `field`(없음 포함) | `emphasis.field: UNKNOWN` |
    | `start`나 `end`가 없음, 범위가 글을 벗어남, `start >= end` | `emphasis: OUT_OF_RANGE` |
    | 범위가 빈칸뿐임, 한 글자(UTF-16 쌍)의 가운데를 자름 | `emphasis: OUT_OF_RANGE` |

  - 가리키는 글이 비어 있으면 글이 비었다는 이유(`text: REQUIRED`)만 온다. 다른 레이아웃에 넣은 `emphasis`는 버린다(모르는 칸과 같다).
- 순서 변경을 별도 경로로 둔다.
  - 왜: 내용 수정과 순서 변경은 검증 규칙과 영향 범위(한 장 vs 여러 장)가 다르다.
- 글 다듬기(`POST /api/deck/slides/{slideId}/polish`)
  - 대상은 한 문장(`STATEMENT`)과 사진+글(`PHOTO_TEXT`) 장의 `text` 칸이고, 글은 20\~500자여야 한다. 요청 본문은 없다. 서버가 저장된 글을 읽는다.
  - 응답. `text`는 서버가 읽어 LLM에 보낸 글이다. `slides`는 제안이다. 1개면 줄인 것이고 2개면 두 장으로 나눈 것이다.

    ```json
    {
      "text": "3분기 매출은 작년 같은 분기보다 42% 늘었고 해지율은 절반으로 줄었습니다",
      "slides": [
        { "layout": "STATEMENT", "content": { "text": "3분기 매출 42% 증가" } },
        { "layout": "STATEMENT", "content": { "text": "해지율은 절반으로" } }
      ]
    }
    ```

  - `slides`의 장은 슬라이드 수정·추가 요청의 본문(`layout`, `content`) 모양 그대로다. 받아들이려면 `slides[0]`을 `PUT /api/deck/slides/{slideId}`로, `slides[1]`이 있으면 `POST /api/deck/slides`로 보낸다. 덱 버전 검사(`If-Match`)와 레이아웃 검증은 그 요청들이 한다.
    - `slides[0]`은 원래 장과 같은 레이아웃이고 글만 다르다(사진+글이면 사진이 그대로 들어 있다). `emphasis`는 들어 있지 않아서 강조는 글 전체로 돌아간다. `slides[1]`은 한 문장이다.
  - 제안은 저장하지 않는다. 이 요청은 덱을 바꾸지 않아서 `If-Match`를 받지 않고 `ETag`도 주지 않는다.
  - 서버가 LLM의 출력에서 검사하는 것: 글이 1\~2개인가, 빈 글이 없는가, 글마다 원문보다 짧은가, 원문에 없는 숫자가 없는가, 만든 장이 레이아웃 규칙을 통과하는가. 뜻이 바뀌지 않았는지는 검사하지 못한다([spec.md](spec.md) "글 다듬기").
  - 실패하는 경우. 어느 경우에도 장은 바뀌지 않는다.

    | 언제 | 응답 | LLM 호출 |
    |---|---|---|
    | 대상이 아닌 레이아웃(`layout: NOT_SUPPORTED`), 글이 20자보다 짧음(`text: TOO_SHORT`), 500자보다 긺(`text: TOO_LONG`) | 400 `VALIDATION_FAILED`, `violations`에 이유 | 0번 |
    | 없는 장, 다른 덱의 장 | 404 `NOT_FOUND` | 0번 |
    | API 키가 없거나 하루 횟수를 셀 수 없음(Redis에 닿지 못함) | 503 `POLISH_UNAVAILABLE`, `Retry-After` | 0번 |
    | 메모 초안과 합쳐 동시 실행 상한(2)만큼 이미 LLM을 부르고 있음 | 503 `QUEUE_FULL`, `Retry-After` | 0번 |
    | 같은 IP가 하루 20번을 넘김 | 429 `RATE_LIMITED`, `Retry-After`(다음 날까지) | 0번 |
    | 서비스 전체가 하루 1,000번을 넘김 | 503 `POLISH_DAILY_LIMIT`, `Retry-After`(다음 날까지) | 0번 |
    | LLM이 오류나 한도 초과로 답함, 연결하지 못함 | 503 `POLISH_UNAVAILABLE`, `Retry-After` | 1\~2번 |
    | LLM이 시간 안에 답하지 않음(요청 전체 20초) | 503 `POLISH_TIMEOUT`, `Retry-After` | 1\~2번 |
    | 출력이 검사를 어겨 한 번 다시 요청했는데 또 어김 | 503 `POLISH_INVALID` | 2번 |

  - 왜 메모 초안의 코드(`DRAFT_*`)를 쓰지 않나: 이름이 기능을 말한다. 화면은 코드로 문장을 고르는데, 초안에는 "[새 발표자료]로 직접 만들어 주세요"가, 다듬기에는 "글을 직접 고쳐 주세요"가 맞다. 붐빔과 내 횟수 초과는 초안과 같은 코드(`QUEUE_FULL`, `RATE_LIMITED`)다.

### 이미지

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| POST | `/api/deck/images/uploads` | 파일 형식, 크기 | 201. 덱 이미지 ID, presigned 업로드 URL, 만료 시각 | 상태 UPLOADING. 형식·크기·덱당 이미지 수 검사. 횟수 제한 |
| POST | `/api/deck/images/{imageId}/complete` | — | 202. 상태 PROCESSING | 업로드 완료 알림. 대기열이 차면 503. 업로드 URL의 유효 시간이 지나고 10분이 더 지나도록 알림이 없으면 서버가 덱 이미지를 지우고, 그 뒤의 알림은 404 |
| POST | `/api/deck/images/pixabay` | `{ "photoId": 113735 }` | 202. 덱 이미지 ID, 상태 PROCESSING, 출처 `PIXABAY`, 작가 이름·작가 링크·사진 페이지 링크 | 서버가 사진 ID로 주소와 작가 정보를 받아 Pixabay 이미지 서버에서 내려받는다. 덱당 이미지 수 검사. 횟수 제한. 대기열이 차면 503 |
| POST | `/api/deck/images/url` | `{ "url": "https://example.com/photo.jpg" }` 주소 2,000자까지 | 202. 덱 이미지 ID, 상태 PROCESSING, 출처 `URL` | 확장 기능. 서버가 주소에서 내려받는다. 주소 형식·덱당 이미지 수 검사. 횟수 제한. URL 가져오기 대기열이 차면 503. 내부 주소 검사(SSRF)와 내려받기 결과는 상태 조회로 안다 |
| GET | `/api/deck/images` | — | 200. 이 덱의 이미지 목록(상태, 크기별 주소, 가로세로, 대표 색, 출처) | "이미 쓴 이미지" 목록 |
| GET | `/api/deck/images/{imageId}` | — | 200. 이미지 하나의 상태 | 처리 완료를 기다릴 때 주기적으로 조회 |
| DELETE | `/api/deck/images/{imageId}` | — | 204 | If-Match. 슬라이드가 쓰는 이미지와 처리 중인 이미지는 409. 이미지 파일과 스토리지 파일은 남는다 |

- 업로드는 2단계다(URL 발급 → 스토리지에 직접 업로드 → 완료 알림).
  - 왜: 파일 바이트가 API 서버를 거치지 않는다.
- 같은 덱에 같은 사진을 다시 올리면 새 덱 이미지는 먼저 있던 덱 이미지로 합쳐진다. 새 ID로 조회하면 먼저 있던 이미지가 오고, 응답의 ID가 요청한 ID와 다르다. 클라이언트는 응답의 ID를 쓴다.
  - 왜: "이 덱에서 쓴 이미지" 목록에 같은 사진이 한 번만 나온다([erd.md](erd.md) `UNIQUE(deck_id, image_file_id)`).
- 처리 완료는 클라이언트가 상태를 주기적으로 조회해서 안다.
  - 왜: 처리 시간이 몇 초 수준이라 SSE나 웹소켓 연결을 유지할 만큼 길지 않다.
- 이미지 삭제는 덱을 바꾸는 요청이다. If-Match를 받고 덱 버전을 올린다.
  - 슬라이드가 쓰는 이미지는 지우지 않는다(409 `IMAGE_IN_USE`). 슬라이드에서 빼거나 바꾼 뒤에 지운다.
    - 왜: 그대로 지우면 슬라이드 내용에 없는 이미지 ID가 남고, 사진이 필수인 레이아웃의 규칙이 깨진다.
  - 처리 중(PROCESSING)인 이미지는 지우지 않는다(409 `IMAGES_PROCESSING`). 끝난 뒤(READY·FAILED)나 올리기 전(UPLOADING)에만 지운다.
  - 왜 If-Match인가: "쓰이는지 검사 → 삭제" 사이에 그 이미지를 넣는 슬라이드 저장이 끼어들 수 있다. 삭제와 슬라이드 저장이 같은 덱 버전 UPDATE를 먼저 하면 둘이 덱 행에서 줄을 서고, 늦은 쪽은 412를 받는다.
  - 덱 이미지 행만 지운다. 이미지 파일 행과 스토리지 파일은 다른 덱이 함께 쓸 수 있어서 남긴다([erd.md](erd.md)).

- URL로 가져오기(`POST /api/deck/images/url`)
  - 요청은 주소의 형식만 본다: `http`·`https`, 기본 포트(80, 443), `user@host` 꼴이 아님, 2,000자 이하. 틀리면 400 `VALIDATION_FAILED`이고(`violations`에 `url`) 덱 이미지가 생기지 않는다.
  - 내부 주소인지와 내려받기의 성패는 요청이 끝난 뒤에 정해진다. 202를 받은 뒤 `GET /api/deck/images/{imageId}`로 안다.
    - 왜: 이름을 IP로 풀고 내려받는 일은 느릴 수 있는 바깥 호출이다. 요청 스레드에서 하지 않는다.
  - 응답에 가져온 주소는 없다. 서버도 저장하지 않는다.
  - 실패하는 경우와 덱 이미지

    | 언제 | 응답 | 덱 이미지 |
    |---|---|---|
    | 주소의 형식이 틀림 | 400 `VALIDATION_FAILED` | 생기지 않는다 |
    | 덱당 이미지 수 상한 | 400 `DECK_LIMIT_EXCEEDED` | 생기지 않는다 |
    | URL 가져오기 대기열(동시 실행 2, 대기 10)이 가득 참 | 503 `QUEUE_FULL`, `Retry-After` | 생기지 않는다 |
    | 같은 IP가 1분에 10번을 넘김 | 429 `RATE_LIMITED`, `Retry-After` | 생기지 않는다 |
    | 이름을 푼 IP가 공개 인터넷 주소가 아님(리다이렉트로 옮겨 간 주소 포함) | 202 뒤에 상태 조회로 안다 | FAILED, 이유 `BLOCKED_ADDRESS` |
    | 내려받기 실패(이름을 풀지 못함, 연결·읽기 시간 초과, 20MB 초과, 리다이렉트 3번 초과, 리다이렉트한 주소의 형식이 틀림, 200이 아닌 응답) | 202 뒤에 상태 조회로 안다 | FAILED, 이유 `DOWNLOAD_FAILED` |
    | 받은 파일이 이미지가 아니거나 너무 큼 | 202 뒤에 상태 조회로 안다 | FAILED, 이유는 업로드와 같다(`UNSUPPORTED_FORMAT`, `PIXEL_LIMIT_EXCEEDED`, `DECODE_FAILED`) |
    | 다 받았는데 이미지 처리 대기열이 가득 참, 서버 쪽 장애 | 202 뒤에 상태 조회로 안다 | FAILED, 이유 없음. 다시 가져오면 된다 |

### 무료 소재 검색

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| GET | `/api/stock-photos?query=&page=` | 검색어(1\~100자), 페이지(1\~25, 없으면 1) | 200. 검색할 수 있는지(`available`)와 사진 목록(사진 ID, 미리보기 주소 둘, 가로세로, 작가 이름, 작가 링크, Pixabay 사진 페이지 링크) | 편집 토큰 필요. 한 페이지 20장. 캐시. 횟수 제한. 외부 실패·한도 초과 시 빈 목록 |

- 응답
  ```json
  { "available": true,
    "photos": [
      { "id": 113735,
        "thumbnailUrl": "https://cdn.pixabay.com/photo/2013/05/26/12/14/flower-113735_150.jpg",
        "previewUrl": "https://pixabay.com/get/g371e..._640.jpg",
        "width": 640, "height": 355,
        "authorName": "blizniak",
        "authorUrl": "https://pixabay.com/users/817/",
        "sourceUrl": "https://pixabay.com/photos/flower-rose-garden-yellow-rose-113735/" } ] }
  ```
  - `thumbnailUrl`: 긴 변 150px. 유효 시간이 없는 주소다. `previewUrl`: 긴 변 640px. 24시간만 유효하다. 화면은 `previewUrl`을 쓰고, 받지 못하면 `thumbnailUrl`로 바꾼다.
  - `width`, `height`: `previewUrl` 사진의 크기. 화면이 사진이 오기 전에 칸의 비율을 잡는 데 쓴다. 가져온 뒤의 크기(긴 변 최대 1280)와 비율이 같다.
  - `authorName`, `authorUrl`, `sourceUrl`: 덱 이미지 응답의 같은 이름 칸과 뜻이 같다. Pixabay가 준 글자 그대로이고, 화면은 텍스트로만 넣는다. 링크 둘은 `https://pixabay.com/`으로 시작하지 않으면 빠진다.
  - `available`이 `false`면 지금 검색할 수 없다는 뜻이고 `photos`는 비어 있다. `true`인데 비어 있으면 결과가 없는 것이다.
  - 사진이 20장보다 적으면 마지막 페이지다.
- 편집 토큰을 요구한다.
  - 왜: 아무나 우리 서버를 Pixabay 무료 프록시로 쓰면 한도가 바닥난다.
- 검색어 길이나 페이지가 범위 밖이면 400 `VALIDATION_FAILED`이고 Pixabay를 부르지 않는다.
  - 왜: Pixabay가 검색어 100자, 검색어당 500장(25쪽)까지만 받는다. 범위 밖 요청을 보내면 외부 한도만 쓴다.
  - 검색어 길이는 정규화한 뒤(앞뒤 공백 제거, 연속 공백 하나로)에 센다.
- 검색은 Pixabay가 실패해도 빈 목록과 200이지만, 가져오기는 503 `STOCK_UNAVAILABLE`이다.
  - 왜: 검색은 "지금은 안 됨"으로 보여도 화면이 깨지지 않는다. 가져오기는 사진 주소와 작가 정보 없이는 진행할 수 없으므로, 덱 이미지를 만들지 않고 다시 시도하라고 알린다.
- 가져오기가 실패하는 경우와 덱 이미지

  | 언제 | 응답 | 덱 이미지 |
  |---|---|---|
  | 없는 사진 ID | 404 `NOT_FOUND` | 생기지 않는다 |
  | 사진 조회 실패(시간 초과, 오류, 한도 초과, 키 없음, 캐시에 닿지 못함) | 503 `STOCK_UNAVAILABLE`, `Retry-After` | 생기지 않는다 |
  | 덱당 이미지 수 상한 | 400 `DECK_LIMIT_EXCEEDED` | 생기지 않는다 |
  | 처리 대기열이 가득 참 | 503 `QUEUE_FULL`, `Retry-After` | 생기지 않는다 |
  | 내려받기 실패(허용하지 않는 주소, 시간 초과, 크기 초과, Pixabay 이미지 서버의 오류) | 202 뒤에 상태 조회로 안다 | FAILED, 이유 `DOWNLOAD_FAILED` |

### PDF

| 메서드 | 경로 | 요청 | 응답 | 비고 |
|---|---|---|---|---|
| POST | `/api/deck/pdf` | — | 202. 작업 ID, 상태 / 같은 버전이 이미 READY면 200 + 다운로드 주소 | 처리 중 이미지가 있으면 409. 대기열이 차면 503. 횟수 제한 |
| GET | `/api/deck/pdf/{jobId}` | — | 200. 상태(QUEUED / RENDERING / READY / FAILED), READY면 다운로드 주소, FAILED면 실패 이유 | 다른 덱의 작업 ID는 404 |

- 두 응답의 본문은 같은 모양이다.
  ```json
  { "id": 12, "status": "READY",
    "downloadUrl": "https://...", "downloadUrlExpiresAt": "2026-12-09T03:05:00Z" }
  ```
  - `downloadUrl`, `downloadUrlExpiresAt`은 READY일 때만, `failureReason`은 FAILED일 때만 있다.
- 작업은 "이 덱의 이 버전" 하나에 하나다([erd.md](erd.md) `UNIQUE(deck_id, deck_version)`). 요청에 본문이 없고, 버전은 요청을 받은 순간의 덱 버전이다.
  - 같은 버전으로 다시 요청하면 새 작업을 만들지 않는다. QUEUED·RENDERING이면 그 작업을 202로, READY면 200과 다운로드 주소로 돌려준다.
  - FAILED면 같은 작업을 다시 대기열에 넣고 202로 돌려준다(작업 ID가 같다).
    - 왜: 버전당 작업이 하나라서, 실패한 작업을 그대로 두면 덱을 고치기 전에는 그 버전의 PDF를 다시 만들 수 없다.
- PDF의 내용은 작업의 덱 버전과 같아야 한다. 기다리는 동안 덱이 바뀌면 그 작업은 그리지 않고 FAILED(`DECK_CHANGED`)로 끝낸다. 화면은 다시 요청해 새 버전의 작업을 만든다.
  - 왜: 인쇄 화면은 그리는 시점의 덱을 읽는다. 그대로 저장하면 "버전 N의 PDF"에 버전 N+1의 내용이 들어가고, 같은 버전 재요청이 틀린 파일을 준다.
- 다운로드 주소는 비공개 저장소의 파일을 잠깐만 읽을 수 있는 주소(presigned GET)다. 조회할 때마다 새로 만들고 5분 뒤 만료된다. 내려받는 파일 이름은 덱 제목이다.
  - 왜: PDF는 편집 권한으로 만든 파일이다. 공개 주소에 두면 주소를 한 번 본 사람이 계속 받을 수 있다.
- 완료는 화면이 상태를 주기적으로 조회해서 안다(이미지 처리와 같다).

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
| GET | `/api/print` | `Authorization: Bearer {renderToken}` | 200. 공유 조회와 같은 내용(이미지는 1920 이하의 크기별 주소) | 렌더링 토큰은 PDF 작업이 만들고 Redis에 짧게 보관하며, 한 번 쓰면 사라진다. 쿼리 수 고정 |

- 왜: 공유 토큰은 해시만 저장해서 서버가 공유 주소를 다시 만들 수 없다. 렌더링 전용 토큰을 따로 발급하면 PDF 작업 하나에만 유효한 권한을 줄 수 있다.
- 렌더링 토큰은 렌더링을 시작할 때 만든다(요청을 받을 때가 아니다). Redis에는 토큰의 해시를 키로 두고, 값에 작업 ID와 덱 버전을 묶는다.
  - 왜: 작업은 대기열에서 몇 분을 기다릴 수 있다. 요청을 받을 때 만들면 2분 유효 시간이 렌더링 전에 끝난다.
- 토큰이 없거나, 이미 썼거나, 만료됐으면 401 `INVALID_TOKEN`. 토큰에 묶인 덱 버전이 지금 덱 버전과 다르면 내용을 주지 않고 412 `VERSION_CONFLICT`이며, 그 작업은 FAILED(`DECK_CHANGED`)가 된다.
- 이미지 주소는 1920 이하의 크기별로 내려간다. 어느 크기를 쓸지는 인쇄 화면이 사진이 그려지는 폭을 보고 고른다.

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
| 400 | `LAYOUT_RULE_VIOLATION` | 레이아웃 규칙 위반(필수 칸 누락, 목차 항목 수, 강조 범위 등). `violations`에 칸별 이유 |
| 400 | `TEAM_MEMBER_LIMIT` | 구성원 페이지에 7명 이상 |
| 400 | `COVER_SLIDE_LOCKED` | 앞·뒤표지를 삭제하거나 옮기려 함, 또는 표지 자리로 옮기려 함 |
| 400 | `INVALID_IMAGE_REFERENCE` | 슬라이드 내용이 이 덱의 것이 아닌 이미지를 가리킴 |
| 400 | `INVALID_CROP` | 이미지 영역 좌표가 0~1 범위를 벗어남 |
| 400 | `DECK_LIMIT_EXCEEDED` | 덱당 슬라이드 수 또는 이미지 수 상한 초과 |
| 400 | `FILE_TOO_LARGE` | 업로드하려는 파일이 크기 상한을 넘음 |
| 401 | `INVALID_TOKEN` | 편집 토큰이 없거나 맞지 않음 |
| 404 | `NOT_FOUND` | 슬라이드·이미지·PDF 작업·공유 토큰·Pixabay 사진을 찾을 수 없음 |
| 409 | `IMAGES_PROCESSING` | 처리 중인 이미지가 있어 PDF를 만들 수 없음, 또는 처리 중인 이미지를 삭제하려 함 |
| 409 | `IMAGE_IN_USE` | 슬라이드가 쓰고 있는 이미지를 삭제하려 함 |
| 409 | `UPLOAD_NOT_FOUND` | 완료 알림을 받았는데 스토리지에 파일이 없음 |
| 412 | `VERSION_CONFLICT` | If-Match의 덱 버전이 현재와 다름. 다시 읽고 재시도. 인쇄용 조회에서는 PDF 작업의 덱 버전이 현재와 다름 |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | 허용하지 않는 파일 형식(JPEG, PNG, WebP 외) |
| 428 | `PRECONDITION_REQUIRED` | 수정 요청에 If-Match가 없음 |
| 429 | `RATE_LIMITED` | IP별 요청 횟수 초과(1분 단위 제한, 메모 초안과 글 다듬기의 하루 횟수). `Retry-After` |
| 500 | `INTERNAL_ERROR` | 서버가 예상하지 못한 오류. 원인은 응답에 넣지 않고 서버 로그에만 남긴다 |
| 503 | `SERVICE_UNAVAILABLE` | DB에 닿지 못하거나 DB가 시간 안에 답하지 않음. DB를 쓰는 모든 요청에서 날 수 있다. 저장하는 요청이면 저장됐는지 알 수 없는 경우가 있으므로 다시 읽어 확인한다. `Retry-After`(5초) |
| 503 | `QUEUE_FULL` | 이미지 처리 또는 PDF 대기열이 가득 참, 또는 메모 초안과 글 다듬기가 함께 쓰는 동시 실행 수를 넘음. `Retry-After` |
| 503 | `STOCK_UNAVAILABLE` | 소재 가져오기에서 Pixabay가 시간 안에 응답하지 않거나 오류·한도 초과를 줌, 또는 API 키나 캐시가 없어 Pixabay를 부르지 못함. `Retry-After` |
| 503 | `DRAFT_UNAVAILABLE` | 메모 초안에서 LLM이 오류를 주거나 닿지 않음, API 키가 없음, 또는 하루 횟수를 세는 Redis에 닿지 못함. `Retry-After` |
| 503 | `DRAFT_TIMEOUT` | 메모 초안에서 LLM이 시간 상한 안에 답하지 않음. `Retry-After` |
| 503 | `DRAFT_INVALID` | 메모 초안에서 LLM의 출력이 다시 요청한 뒤에도 규칙을 어김. 덱은 만들어지지 않는다. `Retry-After` 없음 |
| 503 | `DRAFT_DAILY_LIMIT` | 메모 초안의 서비스 전체 하루 횟수를 모두 씀. `Retry-After`(다음 날 0시까지) |
| 503 | `POLISH_UNAVAILABLE` | 글 다듬기에서 LLM이 오류를 주거나 닿지 않음, API 키가 없음, 또는 하루 횟수를 세는 Redis에 닿지 못함. `Retry-After` |
| 503 | `POLISH_TIMEOUT` | 글 다듬기에서 LLM이 시간 상한 안에 답하지 않음. `Retry-After` |
| 503 | `POLISH_INVALID` | 글 다듬기에서 LLM의 출력이 다시 요청한 뒤에도 검사를 어김. 제안은 없고 장은 그대로다. `Retry-After` 없음 |
| 503 | `POLISH_DAILY_LIMIT` | 글 다듬기의 서비스 전체 하루 횟수를 모두 씀. `Retry-After`(다음 날 0시까지) |

- 공유 토큰이 틀리면 401이 아니라 404다.
  - 왜: 공유 링크는 "있거나 없거나"다. 권한 오류로 응답하면 토큰 형식이 맞는지 같은 힌트를 줄 수 있다.
  - 새로 만들어 끊긴 예전 공유 토큰도 같은 404다. 서버는 예전 해시를 남기지 않아서 "끊긴 링크"와 "없는 링크"를 구분하지 않는다.

### 이미지 실패 이유 (HTTP 에러가 아니라 이미지 상태 FAILED의 이유)

| 이유 | 뜻 |
|---|---|
| `PIXEL_LIMIT_EXCEEDED` | 헤더의 픽셀 수가 상한 초과(디코딩하지 않고 거부) |
| `UNSUPPORTED_FORMAT` | 실제 파일 형식(매직 바이트)이 허용 형식이 아님 |
| `DECODE_FAILED` | 손상된 파일 |
| `DOWNLOAD_FAILED` | Pixabay나 URL에서 내려받기 실패, 시간 초과, 크기 초과, 허용하지 않는 주소(Pixabay) |
| `BLOCKED_ADDRESS` | URL 가져오기에서 이름을 푼 IP가 공개 인터넷 주소가 아님(사설·루프백·링크로컬·메타데이터 등). 리다이렉트로 옮겨 간 주소도 같다 |
| `PROCESSING_TIMEOUT` | 처리 시간 초과 |

### PDF 실패 이유 (HTTP 에러가 아니라 PDF 작업 상태 FAILED의 이유)

| 이유 | 뜻 | 다시 요청하면 |
|---|---|---|
| `DECK_CHANGED` | 작업이 기다리거나 그려지는 동안 덱이 바뀜 | 새 버전의 작업이 생긴다 |
| `RENDER_TIMEOUT` | 렌더링이 시간 상한(60초)을 넘음 | 같은 작업을 다시 만든다 |
| `RENDER_FAILED` | 렌더링 실패(인쇄 화면이 데이터·글꼴·이미지를 받지 못함, Gotenberg 오류, 저장 실패, 렌더링 토큰을 만들지 못함) | 같은 작업을 다시 만든다 |
| `QUEUE_FULL` | 대기열이 가득 차서 받지 못함(요청은 503을 받았다) | 같은 작업을 다시 만든다 |
| `INTERRUPTED` | 서버가 다시 시작되어 끊김 | 같은 작업을 다시 만든다 |
