# 설계 결정: 덱과 슬라이드

## 인증: 토큰이 곧 권한 (#5)
- 로그인이 없다. 덱을 만들면 편집 토큰과 공유 토큰을 응답으로 한 번만 내려 주고, DB에는 SHA-256 해시만 둔다([Tokens](../../src/main/java/com/simplyslides/auth/Tokens.java)).
- 토큰은 `SecureRandom` 32바이트(256비트)를 패딩 없는 Base64 URL 방식으로 쓴 43글자다.
  - 왜 256비트: 명세의 하한은 128비트다. 두 배로 잡아도 드는 것이 글자 21개뿐이다.
  - 왜 bcrypt가 아닌가: 느린 해시는 사람이 고른 비밀번호처럼 추측할 수 있는 값을 지키려는 것이다. 무작위 256비트는 추측할 수 없다. SHA-256은 값이 항상 같아서 유니크 인덱스로 바로 찾는다. 원문끼리 비교하는 코드가 없으니 비교 시간으로 값이 새는 문제도 없다.
- 편집 API는 단수 경로(`/api/deck/...`)이고 경로에 덱 ID가 없다. [필터](../../src/main/java/com/simplyslides/auth/EditTokenAuthenticationFilter.java)가 `Authorization` 헤더의 토큰을 해시해 덱을 찾고, 그 덱이 요청의 대상이 된다. "토큰은 맞는데 다른 덱의 ID"라는 경우가 생기지 않는다.
  - 이 조회가 덱 조회의 첫 쿼리다. 컨트롤러는 필터가 읽은 덱을 그대로 받아서 다시 읽지 않는다.
- Security 필터에서 나가는 401도 다른 에러와 같은 모양이다. 필터는 컨트롤러보다 앞에서 돌아서 `GlobalExceptionHandler`를 저절로 거치지 않는다. 그래서 [진입점](../../src/main/java/com/simplyslides/auth/ProblemAuthenticationEntryPoint.java)이 같은 예외 처리기(`HandlerExceptionResolver`)에 예외를 넘긴다. 에러 JSON을 만드는 코드는 한 곳이다.
- "편집 링크 새로 만들기"는 저장된 해시를 바꾼다. 예전 토큰은 그 순간부터 어떤 덱도 찾지 못한다. 덱 내용이 바뀐 것이 아니라서 덱 버전은 올리지 않는다.
- 감수한 것: 토큰을 잃으면 복구할 수 없다(서버에도 원문이 없다). 편집 요청마다 DB 조회가 한 번 있다.
- 세션 없음(stateless): 권한은 요청마다 토큰으로 판단한다. 서버가 로그인 상태를 기억하지 않으니 재시작하거나 서버를 늘려도 깨질 것이 없다.
- CSRF 끔: CSRF는 브라우저가 쿠키를 자동으로 붙여 보내는 점을 노린 공격이다. 이 서비스는 쿠키로 인증하지 않고 화면이 토큰을 `Authorization` 헤더에 직접 넣는다. 다른 사이트가 사용자 권한으로 요청을 만들 수 없으므로 막을 대상이 없다.
- 로그인이 없으므로 Spring Security가 기본 사용자와 임시 비밀번호를 만드는 자동 설정도 껐다.

## 동시 수정: 덱 버전 하나를 조건부 UPDATE로 올린다 (#7)
- 덱이나 슬라이드를 바꾸는 모든 요청은 다른 변경보다 먼저 이 한 문장을 실행한다([DeckVersionUpdater](../../src/main/java/com/simplyslides/deck/DeckVersionUpdater.java)).
  ```sql
  UPDATE deck SET version = version + 1, updated_at = ? WHERE id = ? AND version = ?   -- ?는 If-Match로 받은 버전
  ```
  바뀐 행이 0이면 412 `VERSION_CONFLICT`, 1이면 계속 진행하고 새 버전을 `ETag`로 돌려준다. `If-Match`가 없으면 428이다.
- 왜 JPA `@Version`이 아닌가
  - 비교할 값이 "방금 읽은 엔티티의 버전"이 아니라 클라이언트가 보낸 버전이다. `@Version`을 써도 이 비교는 따로 해야 한다.
  - 순서 변경은 슬라이드 여러 행만 바꾸고 덱 행은 건드리지 않는다. `@Version`은 덱 엔티티가 바뀔 때만 오르므로 강제로 올리는 잠금 모드를 따로 걸어야 하고, 그 검사는 커밋 직전에 일어난다. 동시 요청 둘이 모두 슬라이드를 밀어 놓은 뒤에야 한쪽이 실패한다.
  - 조건부 UPDATE는 트랜잭션의 첫 문장에서 덱 행을 잠근다. 같은 덱을 바꾸려는 다른 요청은 거기서 기다리고, 앞 요청이 커밋되면 버전이 달라져 0행을 받는다. 슬라이드에는 손도 대지 않고 끝난다.
  - "이미지 처리는 덱 버전을 올리지 않는다"는 규칙은 그 코드가 이 문장을 부르지 않는 것으로 지켜진다.
- `slide (deck_id, position)`이 유니크가 아닌데도 순서가 깨지지 않는 이유가 이 잠금이다. 같은 덱의 변경은 한 번에 하나씩만 진행된다.
- 덱 엔티티에는 setter가 없다. 덱은 UPDATE 문으로만 바꾼다. 엔티티를 고쳐 저장하면 JPA가 모든 컬럼을 다시 써서, 읽은 뒤에 오른 버전을 예전 값으로 덮어쓸 수 있다.
- 확인: 같은 버전의 순서 변경 두 개를 동시에 보내기를 20번 되풀이해, 매번 200 하나와 412 하나이고 순서가 0부터 이어지는지 본다([ConcurrentEditTests](../../src/test/java/com/simplyslides/deck/ConcurrentEditTests.java)).
- 감수한 것
  - 버전이 덱 단위라서, 두 탭이 서로 다른 슬라이드를 고쳐도 나중 저장은 412다. 편집자가 한 명인 서비스라 충돌이 드물고, 화면은 다시 읽고 재시도하면 된다.
  - 같은 덱의 수정은 줄을 선다. 트랜잭션이 짧고(슬라이드 최대 100장) 덱이 다르면 서로 기다리지 않는다.

## 순서 변경: 구간을 한 칸씩 미는 UPDATE 한 문장 (#7)
- 순서는 0부터 빈틈없이 이어지는 정수다. 0은 앞표지, 마지막은 뒷표지.
- 끼워 넣기, 삭제, 순서 변경이 같은 문장을 쓴다([SlideRepository](../../src/main/java/com/simplyslides/slide/SlideRepository.java)).
  ```sql
  UPDATE slide SET position = position + ? WHERE deck_id = ? AND position BETWEEN ? AND ?   -- 첫 ?는 +1 또는 -1
  ```
  예) `[앞, A, B, C, 뒤]`에서 C(3번)를 1번으로: 1~2번(A, B)을 +1 → C를 1로 → `[앞, C, A, B, 뒤]`.
- 트랜잭션 하나에 문장 순서는 항상 같다: 덱 버전 올리기(덱 행 잠금) → 옮길 슬라이드 읽기 → 구간 밀기 → 옮길 슬라이드의 순서 쓰기. 모든 변경이 덱 행을 먼저 잠그므로 잠금 순서가 엇갈려 생기는 교착이 없다.
- 미는 도중에는 같은 순서가 잠깐 둘이 된다. MySQL은 유니크 제약을 행마다 바로 검사하므로 `(deck_id, position)`을 유니크로 두면 이 문장이 실패한다. 그래서 일반 인덱스로 두고, 일관성은 위의 덱 행 잠금이 지킨다.
- 고려한 대안: 순서 값을 띄엄띄엄 두기(1000, 2000, …)나 분수 순서는 옮길 때 한 행만 고치면 된다. 대신 사이가 다 차면 다시 매기는 코드가 필요하고 "0은 앞표지, 마지막은 뒷표지" 같은 불변식을 값으로 확인하기 어렵다. 덱당 100장이라 미는 행이 최대 98개여서 단순한 쪽을 골랐다.
- 표지는 옮길 수 없고, 표지 자리(0번과 마지막)로도 옮길 수 없다. 둘 다 400 `COVER_SLIDE_LOCKED`다.

## 슬라이드 내용: 모양은 레이아웃마다 record, 규칙은 한 곳 (#6)
- 내용은 JSON 한 칸에 둔다([ERD](../erd.md)). DB가 규칙을 검사하지 못하므로 저장 직전에 서버가 검사한다.
- 모양: 레이아웃 하나에 record 하나([SlideContent](../../src/main/java/com/simplyslides/slide/SlideContent.java)).

  | 레이아웃 | content | 필수 |
  |---|---|---|
  | `FRONT_COVER` 앞표지 | `title`, `subtitle`, `image` | `title` |
  | `BACK_COVER` 뒷표지 | `message`, `contact`, `image` | `message` |
  | `TEAM` 구성원 | `members[]`: `name`, `role`, `image` | 1~6명, 각 `name` |
  | `AGENDA` 목차 | `items[]` | 1~7개, 빈 항목 없음 |
  | `STATEMENT` 한 문장 | `text` | `text` |
  | `FULL_PHOTO` 사진 꽉 | `image`, `caption` | `image` |
  | `PHOTO_TEXT` 사진+글 | `image`, `text` | `image`, `text` |
  | `BIG_NUMBER` 큰 숫자 | `number`, `description` | `number` |

  이미지 칸(`image`)은 `{ "imageId": 덱 이미지 ID, "fit": "COVER"|"CONTAIN", "crop": { "x", "y", "width", "height" } }`다. `crop`은 원본에서 보일 사각형을 0~1 비율로 적는다. 잘라낸 파일을 만들지 않으므로 영역을 바꿔도 이미지를 다시 처리하지 않는다.
- 규칙: [LayoutRules](../../src/main/java/com/simplyslides/slide/LayoutRules.java)의 `switch` 하나에 위 표와 같은 순서로 적었다. 레이아웃이 강조를 정하므로 규칙은 "필수 칸이 찼나"뿐이다.
  - `SlideContent`가 sealed 타입이라, 레이아웃을 더하고 규칙을 빠뜨리면 컴파일이 되지 않는다.
  - DB 없이 내용만으로 판단해서 단위 테스트로 확인한다. "이 덱의 이미지인가"만 DB가 필요해서 서비스가 쿼리 한 번으로 따로 확인한다.
- 고려한 대안: 칸마다 검증 애너테이션(`@NotBlank` 등)을 붙이면 규칙이 record 8개에 흩어지고, `TEAM_MEMBER_LIMIT`·`INVALID_CROP`처럼 code가 다른 규칙은 어차피 따로 써야 한다. 모든 레이아웃이 같은 칸 묶음을 쓰는 모양은 타입 하나로 끝나지만, 레이아웃에 없는 칸이 섞여 저장된다.
- 요청에 레이아웃에 없는 칸이 있으면 버린다. 레이아웃을 바꾸면 남는 칸이 저장되지 않는다.
- 글자는 HTML로 해석하거나 바꾸지 않고 받은 그대로 저장하고 돌려준다. 글자 수는 규칙으로 막지 않는다. 저장 안전용 상한만 둔다(슬라이드 한 장의 내용 JSON 50,000자, 덱 제목 200자).
- 내용은 통째로 바꾼다(PUT). 응답에는 저장된 JSON을 다시 해석하지 않고 그대로 넣는다.
- 감수한 것: 내용 모양을 바꾸면 이미 저장된 JSON을 옮기는 일이 SQL 마이그레이션이 아니라 코드의 몫이 된다.

## 공유 조회: ETag로 다시 읽기를 줄인다 (#11)
- ETag는 `"{덱 버전}-{덱 이미지의 마지막 상태 변경 시각}"`이다([SharedDeckHead](../../src/main/java/com/simplyslides/deck/SharedDeckHead.java)).
  - 왜 덱 버전만 쓰지 않나: 이미지 처리가 끝나도 덱 버전은 오르지 않는다(편집 중 저장이 412가 되지 않게). 그런데 공유 화면의 내용은 달라진다(처리 중 → 이미지). 그래서 이미지 쪽 변화를 따로 넣는다.
- 첫 쿼리 하나가 덱 한 건과 이미지 집계(`MAX(status_changed_at)`)를 함께 읽는다. `If-None-Match`와 같으면 슬라이드를 읽지 않고 본문 없이 304를 돌려준다.
- `Cache-Control: no-cache`를 직접 붙인다. 붙이지 않으면 Spring Security의 기본값(`no-store`) 때문에 브라우저가 응답을 저장하지 않아서 `If-None-Match`를 보낼 일이 없다. `no-cache`는 "저장하되 쓸 때마다 물어보라"는 뜻이다.
- 응답의 `images`에는 슬라이드가 실제로 쓰는 이미지만 넣는다. 올리기만 하고 쓰지 않은 사진의 주소가 공유 링크로 나가지 않는다.
- 크기별 이미지 주소는 저장하지 않고 내용 해시와 원본 가로 크기로 계산한다(`{해시}/{가로}.webp`, 원본보다 큰 크기는 없다).
- 틀린 공유 토큰은 401이 아니라 404다. 응답에 편집 토큰, 해시, 덱 버전은 없다.
- 쿼리 수는 [성능 측정 5](../performance.md#5-공유-조회-etag304)에 있다.
