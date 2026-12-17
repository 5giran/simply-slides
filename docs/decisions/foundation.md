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
