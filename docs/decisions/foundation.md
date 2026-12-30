# 설계 결정: 공통 뼈대

## Flyway 첫 마이그레이션은 문자 집합만 고정한다
- [V1](../../src/main/resources/db/migration/V1__database_charset.sql)은 데이터베이스 기본 문자 집합을 `utf8mb4` / `utf8mb4_0900_ai_ci`로 고정한다. 테이블은 만들지 않는다.
- 왜: 슬라이드 글자에 이모지가 들어올 수 있다. DB를 누가 어떤 옵션으로 만들었든(로컬, 테스트, 운영) 이후 테이블이 같은 문자 집합을 상속하게 한다.
- 확인: StackCompatibilityTests에서 이모지(4바이트 문자)를 저장하고 그대로 읽어 본다.
- 도메인 테이블을 지금 만들지 않은 이유: 컬럼과 타입은 각 기능을 구현할 때 정한다([ERD](../erd.md)).

## 스키마는 Flyway만 바꾼다
- `spring.jpa.hibernate.ddl-auto=validate`: JPA는 엔티티와 스키마가 맞는지 검사만 한다. 스키마 변경 이력이 마이그레이션 파일에만 남는다.
- `spring.jpa.open-in-view=false`: 응답을 쓰는 동안 DB 커넥션을 잡고 있지 않는다. 지연 로딩이 서비스 밖에서 조용히 쿼리를 내는 것도 막는다(N+1 금지 규칙).

## 테스트는 실제 컨테이너로 한다
- MySQL과 Redis는 `@ServiceConnection`으로 연결 정보를 자동 주입한다. 접속 주소를 테스트 설정 파일에 적지 않는다.
- Gotenberg는 Testcontainers 전용 모듈이 없어 `GenericContainer`로 띄우고 `/health`가 200이 될 때까지 기다린다.
- 테스트가 쓰는 이미지 태그는 `TestcontainersConfiguration` 한 곳에서만 고정한다(`latest` 금지). `compose.yaml`도 같은 태그를 쓴다.
- MinIO는 `@ServiceConnection`이 지원하지 않아서, 컨테이너 주소를 `app.storage.*` 프로퍼티로 넣어 주는 빈(`DynamicPropertyRegistrar`)을 같은 파일에 둔다. 앱은 운영과 같은 S3 클라이언트 코드로 MinIO에 붙는다.
- Gotenberg의 접속 설정(프로퍼티 이름, 클라이언트 빈)은 아직 만들지 않았다. 쓰는 기능(#14 PDF)에서 정한다.

## 에러 응답: 봉투 없이, Problem Details + `code`
- 성공은 리소스 JSON을 그대로, 에러는 RFC 9457 Problem Details(`application/problem+json`)에 `code`를 더해 내린다. 모든 예외를 [GlobalExceptionHandler](../../src/main/java/com/simplyslides/common/error/GlobalExceptionHandler.java) 한 곳에서 바꾼다.
- 왜 봉투(`{success, data}`)가 없나: 성공 여부는 HTTP 상태 코드가 이미 말해 준다. 에러 모양은 직접 만들지 않고 표준을 따랐다(Spring이 기본 지원).
- 왜 `code`인가: 화면은 사람이 읽는 문장(`detail`)이 아니라 고정된 `code`로 분기한다. 문장을 고쳐도 화면이 깨지지 않는다.
- [ErrorCode](../../src/main/java/com/simplyslides/common/error/ErrorCode.java)는 [api.md](../api.md) 에러 코드 표와 1:1이다. 테스트가 문서의 표를 읽어 enum과 비교하므로 한쪽만 고치면 빌드가 깨진다.
- Spring이 스스로 만드는 에러는 표에 뜻이 맞는 코드가 있는 상태(400, 404, 500)에만 `code`를 붙인다. 405·406·415 같은 상태는 `code` 없이 표준 Problem Details만 내려간다.
  - 왜: `code`는 화면이 분기하려고 두는 값인데, 화면은 이런 상태를 만날 일이 없다(잘못 만든 요청만 만난다). 쓰이지 않을 코드로 명세를 늘리지 않았다.
  - 감수한 것: "모든 에러에 `code`가 있다"는 보장은 없다. 화면은 `code`가 없으면 HTTP 상태로 처리한다.
- 예외 클래스는 `ErrorCode`를 담는 `ApiException` 하나다. 기능별 예외 계층은 응답이 달라지지 않는 한 만들지 않는다.

## 예상하지 못한 예외는 응답에서 숨긴다
- 처리하지 못한 예외는 500 `INTERNAL_ERROR`만 내려가고, 예외 메시지와 스택은 서버 로그에만 남는다.
- 왜: 예외 메시지에는 SQL, 테이블 이름, 내부 주소가 섞여 나올 수 있다. 사용자에게는 쓸모가 없고 공격자에게는 내부 구조의 힌트가 된다.
- 확인: 테스트가 내부 주소가 든 예외를 던지고, 응답 본문에 그 문자열과 예외 클래스 이름이 없는지 본다.

## DB를 기다리는 시간에 상한을 둔다 (#97)
- 고른 값([application.properties](../../src/main/resources/application.properties)): 커넥션을 기다리는 시간 3초, 커넥션 검사 1초, 쿼리의 답을 기다리는 시간(`socketTimeout`) 10초.
- 왜: 기본값은 30초, 5초, 무제한이다. DB가 멈추면 요청이 스레드를 쥔 채 그만큼 기다리고, 몰리면 DB를 쓰지 않는 화면까지 멈춘다. 전후 수치는 [성능 측정](../performance.md#db가-멈췄을-때의-실패-응답-97)에 있다.
- 왜 3초인가: 처음에는 2초로 정했다. 로컬에서 조회 300개가 한꺼번에 와도 가장 느린 것이 1.2초였기 때문이다. 운영과 같은 사양의 서버에서 다시 재니 예열된 뒤에는 1.5\~1.7초였지만, 앱을 막 띄운 직후에는 DB가 정상인데도 300개 중 11\~33개가 503을 받았다. 3초에서는 0개였다(3번씩). 배포할 때마다 앱이 다시 뜨므로 막 띄운 상태를 기준으로 골랐다.
- 왜 `socketTimeout`이 따로 필요한가: 풀은 0.5초 안에 쓴 커넥션을 검사 없이 내준다. 연결은 살아 있는데 DB가 답하지 않으면, 그 커넥션으로 보낸 쿼리에는 커넥션 대기 상한이 닿지 않는다. 여기까지 기다리는 요청은 커넥션 수(10)만큼이다.
- 감수한 것
  - DB가 멈췄을 때 다른 화면도 2초로 둘 때보다 1초쯤 더 멈춘다(임시 서버에서 홈 최대 2.1초 → 3.1초).
  - DB가 멀쩡해도 커넥션 10개가 모두 3초 넘게 쓰이면, 전에는 기다렸다가 성공했을 요청이 503을 받는다.
  - 10초 넘게 걸리는 쿼리는 정상이어도 끊긴다. Flyway도 같은 연결 설정을 쓰므로, 큰 테이블을 바꾸는 마이그레이션은 이 값을 확인해야 한다.
  - `socketTimeout`에 걸린 요청은 20초쯤에 끝난다. 드라이버가 TLS 연결을 닫을 때 같은 시간을 한 번 더 기다린다. 요청을 10초에 끝내려면 5초로 두면 되지만, 그러면 5초 넘는 정상 쿼리가 끊긴다.
  - 저장하는 요청이 커밋의 답을 기다리다 끊기면, 저장됐는지 서버도 모른 채 503을 준다.

## DB에 닿지 못하면 500이 아니라 503이다 (#97)
- 503 `SERVICE_UNAVAILABLE`과 `Retry-After: 5`를 준다. 요청이 틀린 것도, 코드가 잘못된 것도 아니고 잠시 뒤 다시 하면 되는 상태라서다. 500은 고쳐야 할 버그로 남겨 둔다.
- 코드 이름에 DB를 쓰지 않았다. 화면이 할 말("잠시 뒤에 다시")은 같고, 내부 구조를 알릴 이유가 없다.
- 예외 종류가 아니라 안에 든 `SQLException`으로 고른다([GlobalExceptionHandler](../../src/main/java/com/simplyslides/common/error/GlobalExceptionHandler.java)). 같은 원인이 트랜잭션 시작, 쿼리, 롤백 중 어디서 났는지에 따라 다른 Spring 예외로 싸여 온다.
  - SQLSTATE가 08(연결 문제)로 시작하거나, 풀이 커넥션을 내주지 못한 것이거나, 풀이 버린 커넥션을 다시 쓴 것(`Connection is closed`)이다.
  - 감수한 것: 마지막 것은 SQLSTATE도 전용 예외도 없어서 메시지로 고른다. HikariCP가 문장을 바꾸면 500으로 돌아간다. 테스트가 커넥션을 실제로 끊어서 지킨다.
- 편집 토큰을 확인하는 필터도 같은 처리기로 넘긴다. 필터에서 난 예외는 GlobalExceptionHandler를 저절로 거치지 않는다. 401로 답하지 않는 이유는 화면이 멀쩡한 편집 링크를 끊긴 것으로 보게 되기 때문이다.
- DB가 멈춘 동안에는 모든 요청이 실패하므로 앱은 경고 한 줄만 남기고 스택은 남기지 않는다.
- 확인: [DatabaseOutageTests](../../src/test/java/com/simplyslides/common/error/DatabaseOutageTests.java)가 MySQL 컨테이너를 실제로 멈추고, 일시 정지하고, 커넥션을 끊는다.
