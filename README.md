# Simply Slides

휴대폰으로 빠르게 직접 만드는 발표자료. 발표를 잘하는 사람의 구성 원칙(한 페이지에 하나의 강조)을 서비스 규칙으로 강제한다.

- 기획 문서: [제품 규칙](docs/spec.md) · [ERD](docs/erd.md) · [API](docs/api.md) · [완료 조건](docs/acceptance.md) · [성능 측정 계획](docs/perf-plan.md)
- 작업 규칙: [CLAUDE.md](CLAUDE.md)

## 실행과 테스트

필요한 것: JDK 25, Docker.

```bash
./gradlew build      # 컴파일 + 테스트 (Testcontainers가 MySQL, Redis, MinIO, Gotenberg를 띄운다)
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

`.env`의 MySQL 비밀번호는 volume을 처음 만들 때만 적용된다. 나중에 바꾸려면 `docker compose down -v`로 volume을 지우고 다시 띄운다.

## 확인한 버전 (2026-12-01)

고정 스택 전체가 Java 25 + Spring Boot 4.x에서 함께 빌드되고 동작하는지 첫날 확인했다([#2](https://github.com/5giran/simply-slides/issues/2)).

| 구분 | 버전 | 정한 방법 |
|---|---|---|
| Java | 25 (툴체인) | 고정 스택 |
| Spring Boot | 4.2.0 | start.spring.io의 4.x 최신 안정판 |
| Gradle | 9.9.3 (Kotlin DSL) | start.spring.io가 만든 wrapper |
| Spring Framework / Security / Data JPA·Redis | 7.1.0 / 7.2.0 / 4.2.0 | Spring Boot가 관리 |
| Hibernate ORM | 7.4.15 | Spring Boot가 관리 |
| Flyway (`flyway-core`, `flyway-mysql`) | 12.11.0 | Spring Boot가 관리 |
| MySQL Connector/J | 26.10.0 | Spring Boot가 관리 |
| Lettuce (Redis 클라이언트) | 7.8.0 | Spring Boot가 관리 |
| JUnit / Testcontainers | 6.1.3 / 2.0.5 | Spring Boot가 관리 |
| AWS SDK for Java v2 (`s3`) | 2.59.14 | 직접 지정 (BOM) |
| scrimage (`scrimage-core`, `scrimage-webp`) | 4.6.11 (cwebp 1.4.0 포함) | 직접 지정 |

| 컨테이너 이미지 | 태그 | 비고 |
|---|---|---|
| MySQL | `mysql:8.4` | 고정 스택. 테스트에서 `SELECT VERSION()`으로 8.4인지 확인한다 |
| Redis | `redis:8.12` | 명세에 버전이 없어 최신 안정판으로 고정 |
| MinIO | `cgr.dev/chainguard/minio@sha256:fdbc0d5b…` (RELEASE.2026-11-23) | 공식 이미지가 내려가서 대체. 아래 "호환성 문제" 참고 |
| Gotenberg | `gotenberg/gotenberg:9.11-chromium` | LibreOffice가 빠진 chromium 전용 이미지 |
| 앱 빌드 / 실행 | `eclipse-temurin:25-jdk-noble` / `eclipse-temurin:25-jre-noble` | [Dockerfile](Dockerfile). Ubuntu 24.04 기반 Temurin 25 |

컨테이너 이미지 태그는 [TestcontainersConfiguration](src/test/java/com/simplyslides/TestcontainersConfiguration.java)(테스트)과 [compose.yaml](compose.yaml)(실행) 두 곳에 있고 같게 유지한다.

확인 방법은 [StackCompatibilityTests](src/test/java/com/simplyslides/StackCompatibilityTests.java) 하나다. 컨테이너 네 개를 띄운 애플리케이션 컨텍스트에서 다음을 실제로 해 본다.

- Flyway 첫 마이그레이션이 MySQL 8.4에 적용된다
- Redis에 값을 쓰고 읽는다
- AWS SDK v2로 MinIO에 버킷을 만들고 파일을 올리고 읽는다
- Gotenberg가 HTML을 PDF로 만든다
- scrimage가 품질을 지정한 손실 WebP를 만든다

## 호환성 문제와 해결

### MinIO 공식 Docker 이미지를 받을 수 없다
- 문제: `minio/minio`가 Docker Hub와 quay.io에서 모두 내려가 있다(2026-12-01 확인, `docker manifest inspect` 실패). Testcontainers `MinIOContainer`의 기본 이미지도 같은 이름이라 그대로는 뜨지 않는다.
- 해결: Chainguard가 빌드하는 `cgr.dev/chainguard/minio`로 바꾸고, `asCompatibleSubstituteFor("minio/minio")`로 `MinIOContainer`에 넘긴다.
- 무료로 받을 수 있는 태그가 `latest`뿐이라 태그 대신 다이제스트로 고정했다. 버전을 올릴 때는 [TestcontainersConfiguration](src/test/java/com/simplyslides/TestcontainersConfiguration.java)의 다이제스트를 바꾼다.
- 고려한 대안: 커뮤니티 포크 이미지(`pgsty/minio`)는 태그로 고정할 수 있지만 배포처를 믿을 근거가 약하다. 마지막 공식 릴리스의 미러(`coollabsio/minio`)는 1년 넘게 갱신되지 않았다.
- 운영 스토리지는 Cloudflare R2라서 이 이미지는 테스트와 로컬 실행에만 쓴다.

### 문제는 아니었지만 달라진 것
- Spring Boot 4는 스타터 이름이 바뀌었다(`spring-boot-starter-webmvc`, `spring-boot-starter-flyway`, 기능별 `*-test` 스타터). 직접 쓰지 않고 start.spring.io가 만든 목록을 그대로 썼다.
- Testcontainers 2.x는 모듈 이름과 패키지가 바뀌었다(`org.testcontainers:testcontainers-mysql`, `org.testcontainers.mysql.MySQLContainer`).
- Gotenberg는 메이저 버전이 9다. `/health`와 `/forms/chromium/convert/html` 경로는 그대로 동작한다.
- Spring Framework 7의 `ProblemDetail`은 `type`을 따로 정하지 않으면 JSON에서 생략한다(RFC 9457: 없으면 `about:blank`). [api.md](docs/api.md) 예시를 실제 응답에 맞췄다.
- Java 25에서 테스트를 돌리면 Mockito(byte-buddy)가 에이전트를 동적으로 붙인다는 JVM 경고가 나온다. 동작에는 영향이 없어 그대로 두었다.

## 설계 결정

### WebP 인코딩: scrimage-webp
Java에는 표준 WebP 인코더가 없어서 후보를 비교했다. 모두 Java 25(mac arm64)에서 직접 돌려 봤다.

| 후보 | 방식 | 품질 지정 | 네이티브 의존 | 유지보수 | 결과 |
|---|---|---|---|---|---|
| `scrimage-webp` 4.6.11 | jar에 든 cwebp를 외부 프로세스로 실행 | 0~100 | 정적 링크 바이너리(linux x86-64·aarch64 포함). glibc·musl 모두 실행됨 | 2026-10 릴리스 | **선택** |
| `com.github.usefulness:webp-imageio` 0.11.0 | ImageIO 플러그인 + JNI | 0~1 | glibc에 링크된 `.so`(Alpine 불가). Java 25에서 native access 경고 | 2026-06 릴리스 | 탈락 |
| `org.sejda.imageio:webp-imageio` 0.1.6 | 위와 같음(원본) | 0~1 | linux aarch64 없음 | 2020 이후 릴리스 없음 | 탈락 |
| TwelveMonkeys `imageio-webp` 3.15.3 | 순수 Java | — | 없음 | 활발 | 읽기 전용이라 탈락 |
| cwebp 직접 호출 | `ProcessBuilder` | 0~100 | 이미지·로컬·CI마다 cwebp 설치 필요 | — | 탈락 |

- 두 유력 후보는 같은 libwebp를 써서 결과 파일이 바이트까지 같았다. 1920x1080 한 장에 JNI는 약 75~90ms, 프로세스 방식은 약 156ms였다.
- scrimage를 고른 이유
  - 네이티브 코드가 JVM 밖에서 돈다. 깨진 이미지로 libwebp가 죽어도 JVM은 살아 있고, 멈추면 프로세스를 죽일 수 있다. JNI는 둘 다 안 된다.
  - 정적 링크라서 베이스 이미지(glibc/musl)와 아키텍처(x86-64/arm64)를 가리지 않는다. jar에서 꺼낸 바이너리를 Debian·Alpine 컨테이너에서 arm64와 amd64(에뮬레이션)로 돌려 확인했다.
  - 느린 만큼의 차이는 동시 실행 2개 상한 아래에서는 병목이 아니다.
- 대가: jar가 22MB 늘고, 이미지마다 프로세스 생성과 임시 파일 왕복이 생긴다.

이미지 처리(#9)를 구현할 때 지킬 것
- **처리 시간 상한**: scrimage의 타임아웃은 5분으로 고정되어 있고 바꿀 API가 없다. 대신 변환 스레드가 인터럽트되면 scrimage가 cwebp 프로세스를 끝내고 임시 파일을 지운다. 그래서 처리용 스레드 풀에서 `Future.get(timeout)` 뒤 `cancel(true)`로 상한을 지킨다. 60초 동안 멈추는 가짜 cwebp로 시험했을 때 1초 타임아웃 직후 자식 프로세스가 남지 않았다. 종료 신호는 SIGTERM(`Process.destroy`)이다.
- **화질 측정**: 들어 있는 cwebp는 `-print_ssim`을 지원하지만 scrimage는 인자를 고정해서 넘기므로 앱 코드로는 쓸 수 없다. [성능 측정 계획](docs/perf-plan.md)의 WebP 품질 결정은 cwebp를 직접 부르는 측정 스크립트로 한다. 출력 단위가 0~1이 아니라 dB라서, SSIM 기준치(0.98)로 바꾸는 환산식은 측정할 때 libwebp 문서로 확인한다.

배포(#3 Docker 이미지, #4 서버)에서 주의할 것
- scrimage는 처음 쓸 때 cwebp를 임시 폴더(`java.io.tmpdir`)에 풀고 실행 권한을 준다. 컨테이너의 `/tmp`가 읽기 전용이거나 `noexec`로 마운트되어 있으면 실패한다.
- 피하는 방법: 이미지에 cwebp를 따로 두고 JVM 옵션 `-Dcom.sksamuel.scrimage.webp.binary.dir=<폴더>`로 가리킨다. 또는 `/tmp`를 실행 가능한 상태로 둔다.
- amd64는 에뮬레이션으로만 확인했다. 실제 서버 아키텍처에서 한 번 더 확인한다.
- 확인([#3](https://github.com/5giran/simply-slides/issues/3)): [Dockerfile](Dockerfile)로 만든 이미지에서 root가 아닌 사용자(`app`)로 WebP 변환을 돌렸다. cwebp가 `/tmp`에 풀리고 실행됐다(arm64). 그래서 `/tmp`는 그대로 두고 JVM 옵션은 더하지 않았다.

### Flyway 첫 마이그레이션은 문자 집합만 고정한다
- [V1](src/main/resources/db/migration/V1__database_charset.sql)은 데이터베이스 기본 문자 집합을 `utf8mb4` / `utf8mb4_0900_ai_ci`로 고정한다. 테이블은 만들지 않는다.
- 왜: 슬라이드 글자에 이모지가 들어올 수 있다. DB를 누가 어떤 옵션으로 만들었든(로컬, 테스트, 운영) 이후 테이블이 같은 문자 집합을 상속하게 한다.
- 확인: StackCompatibilityTests에서 이모지(4바이트 문자)를 저장하고 그대로 읽어 본다.
- 도메인 테이블을 지금 만들지 않은 이유: 컬럼과 타입은 각 기능을 구현할 때 정한다([ERD](docs/erd.md)).

### 스키마는 Flyway만 바꾼다
- `spring.jpa.hibernate.ddl-auto=validate`: JPA는 엔티티와 스키마가 맞는지 검사만 한다. 스키마 변경 이력이 마이그레이션 파일에만 남는다.
- `spring.jpa.open-in-view=false`: 응답을 쓰는 동안 DB 커넥션을 잡고 있지 않는다. 지연 로딩이 서비스 밖에서 조용히 쿼리를 내는 것도 막는다(N+1 금지 규칙).

### 테스트는 실제 컨테이너로 한다
- MySQL과 Redis는 `@ServiceConnection`으로 연결 정보를 자동 주입한다. 접속 주소를 테스트 설정 파일에 적지 않는다.
- Gotenberg는 Testcontainers 전용 모듈이 없어 `GenericContainer`로 띄우고 `/health`가 200이 될 때까지 기다린다.
- 테스트가 쓰는 이미지 태그는 `TestcontainersConfiguration` 한 곳에서만 고정한다(`latest` 금지). `compose.yaml`도 같은 태그를 쓴다.
- MinIO와 Gotenberg의 접속 설정(프로퍼티 이름, 클라이언트 빈)은 아직 만들지 않았다. 쓰는 기능(#8 업로드, #14 PDF)에서 정한다.

### 에러 응답: 봉투 없이, Problem Details + `code`
- 성공은 리소스 JSON을 그대로, 에러는 RFC 9457 Problem Details(`application/problem+json`)에 `code`를 더해 내린다. 모든 예외를 [GlobalExceptionHandler](src/main/java/com/simplyslides/common/error/GlobalExceptionHandler.java) 한 곳에서 바꾼다.
- 왜 봉투(`{success, data}`)가 없나: 성공 여부는 HTTP 상태 코드가 이미 말해 준다. 에러 모양은 직접 만들지 않고 표준을 따랐다(Spring이 기본 지원).
- 왜 `code`인가: 화면은 사람이 읽는 문장(`detail`)이 아니라 고정된 `code`로 분기한다. 문장을 고쳐도 화면이 깨지지 않는다.
- [ErrorCode](src/main/java/com/simplyslides/common/error/ErrorCode.java)는 [api.md](docs/api.md) 에러 코드 표와 1:1이다. 테스트가 문서의 표를 읽어 enum과 비교하므로 한쪽만 고치면 빌드가 깨진다.
- Spring이 스스로 만드는 에러는 표에 뜻이 맞는 코드가 있는 상태(400, 404, 500)에만 `code`를 붙인다. 405·406·415 같은 상태는 `code` 없이 표준 Problem Details만 내려간다.
  - 왜: `code`는 화면이 분기하려고 두는 값인데, 화면은 이런 상태를 만날 일이 없다(잘못 만든 요청만 만난다). 쓰이지 않을 코드로 명세를 늘리지 않았다.
  - 감수한 것: "모든 에러에 `code`가 있다"는 보장은 없다. 화면은 `code`가 없으면 HTTP 상태로 처리한다.
- 예외 클래스는 `ErrorCode`를 담는 `ApiException` 하나다. 기능별 예외 계층은 응답이 달라지지 않는 한 만들지 않는다.

### 예상하지 못한 예외는 응답에서 숨긴다
- 처리하지 못한 예외는 500 `INTERNAL_ERROR`만 내려가고, 예외 메시지와 스택은 서버 로그에만 남는다.
- 왜: 예외 메시지에는 SQL, 테이블 이름, 내부 주소가 섞여 나올 수 있다. 사용자에게는 쓸모가 없고 공격자에게는 내부 구조의 힌트가 된다.
- 확인: 테스트가 내부 주소가 든 예외를 던지고, 응답 본문에 그 문자열과 예외 클래스 이름이 없는지 본다.

### Security: 지금은 전부 허용, 세션 없음, CSRF 끔
- Spring Security는 의존성만 넣어도 모든 요청을 401로 막는다. 아직 인증 기능이 없어서 [SecurityConfig](src/main/java/com/simplyslides/common/config/SecurityConfig.java)에서 전부 허용했다. 편집 토큰 인증과 보안 헤더를 만들 때 좁힌다.
- 세션 없음(stateless): 권한은 요청마다 토큰으로 판단한다. 서버가 로그인 상태를 기억하지 않으니 재시작하거나 서버를 늘려도 깨질 것이 없다.
- CSRF 끔: CSRF는 브라우저가 쿠키를 자동으로 붙여 보내는 점을 노린 공격이다. 이 서비스는 쿠키로 인증하지 않고 화면이 토큰을 `Authorization` 헤더에 직접 넣는다. 다른 사이트가 사용자 권한으로 요청을 만들 수 없으므로 막을 대상이 없다.
- 로그인이 없으므로 Spring Security가 기본 사용자와 임시 비밀번호를 만드는 자동 설정도 껐다.

### compose: 호스트 포트는 app만 연다
- [compose.yaml](compose.yaml)에서 `ports`가 있는 서비스는 app 하나다. MySQL, Redis, MinIO, Gotenberg는 compose 내부 네트워크에서 서비스 이름으로만 접근된다.
- 왜: Gotenberg는 받은 주소를 그대로 여는 브라우저라서 바깥에 열리면 내부망을 들여다보는 통로(SSRF)가 된다. DB와 Redis도 앱 말고는 접속할 이유가 없다.
- 앱은 `healthcheck` + `depends_on: service_healthy`로 MySQL과 Redis가 준비된 뒤에 시작한다. MySQL은 `127.0.0.1`(TCP)로 확인한다. 첫 실행 때 초기화용 임시 서버는 소켓만 열어서, 소켓으로 확인하면 준비 전에 통과하기 때문이다.
- 접속 정보와 비밀번호는 `.env` → 환경 변수로만 들어온다. `application.properties`와 `compose.yaml`에는 적지 않는다.

### 메모리 상한은 컨테이너별로 건다
- app과 Gotenberg에 각각 `mem_limit`을 건다. Gotenberg는 `memswap_limit`도 같은 값으로 걸어 스왑을 막는다. 값은 `.env`에 있다([.env.example](.env.example)).
- 왜: 크롬은 JVM 힙 밖에서 메모리를 써서 `-Xmx`로 막을 수 없다. 컨테이너를 나누고 상한을 걸면, 렌더링이 상한을 넘겨도 그 영향이 Gotenberg 컨테이너 안에서 끝나고 API 서버와 DB는 계속 응답한다.
- 상한을 넘기면 일어나는 일(직접 잰 결과): 컨테이너 안의 크롬 프로세스만 강제 종료되고 Gotenberg는 그 요청에 503을 돌려준다. 컨테이너는 계속 떠 있고 다음 요청은 정상 처리됐다. `restart`는 Gotenberg 자체가 죽어 컨테이너가 내려가는 경우를 위한 것이다.
- 스왑을 막은 이유: `mem_limit`만 걸면 RAM만 묶인다. 호스트에 스왑이 있으면 넘친 몫이 스왑으로 가서, 상한을 넘는 요청이 실패하는 대신 느리게 성공했다(1GB 상한에서 스왑 325MiB 사용). 서버를 다른 서비스와 나눠 쓰므로 상한은 스왑까지 포함해 지켜져야 하고, 실패는 503으로 빨리 드러나는 편이 원인을 찾기 쉽다.
  - 감수한 것: 상한을 넘는 덱은 느리게라도 성공할 기회가 없다.
- 잴 때 본 예외: 필요한 메모리가 상한과 비슷하면 크롬이 바로 종료되지 않고, Gotenberg 전체가 1분 넘게 응답하지 않다가 회복했다. 그래서 앱 쪽 렌더링 타임아웃이 따로 필요하다.
- app은 컨테이너 상한과 JVM 힙 상한을 따로 둔다. 힙 밖 메모리(스레드 스택, 클래스 정보)와 cwebp 프로세스가 쓸 몫이 필요하다.
- 상한 값을 고른 이유
  - 서버 한 대를 다른 서비스와 나눠 쓴다. 이 서비스의 메모리 몫은 4GB다(OS와 Nginx는 몫 밖).

    | 컨테이너 | 상한 | 근거 |
    |---|---|---|
    | app | 1g (힙 512m) | [성능 측정 계획](docs/perf-plan.md)의 측정 조건 |
    | Gotenberg | 1536m | 아래 측정 |
    | MySQL | 아직 없음(예산 768MiB) | 빈 DB로 쉬는 상태에서 449MiB |
    | Redis | 아직 없음(예산 128MiB) | 쉬는 상태에서 21MiB |

    합계 3.4GB, 남는 몫 0.6GB. MySQL과 Redis의 상한은 서버 배포 구성([#4](https://github.com/5giran/simply-slides/issues/4))에서 건다. 그 전까지 두 값은 강제되지 않는 예산이다.
  - Gotenberg는 슬라이드 수 상한(100장)에 사진을 한 장씩 넣은 덱으로 쟀다. "필요한 메모리"는 비울 수 있는 파일 캐시를 뺀 값이다.

    | 100장 덱의 사진 크기 | 필요한 메모리 | 1g | 1536m | 렌더링 시간 | PDF 크기 |
    |---|---|---|---|---|---|
    | 2048x1152 | 1,113MiB | 실패(503) 2/2 | 성공 6/6 | 16.5초 | 208MB |
    | 1920x1080 | 1,049MiB | 실패 2/2 | 성공 2/2 | 14.3초 | 170MB |
    | 1280x720 | 695MiB | 성공 1/1 | | 4.0초 | 42MB |
    | 1080x608 | 576MiB | 성공 1/1 | | 2.7초 | 24MB |

    사진 3장씩 300장(덱당 이미지 수 상한, 1080x608)을 넣은 100장 덱은 714MiB가 필요했고 1g와 1536m 모두에서 성공했다.
  - 왜 1536m인가: 서버가 만드는 가장 큰 크기(1920)의 사진으로 채운 100장 덱이 통과하고, 그때 상한의 68%를 쓴다. 1g는 이 덱에서 실패한다. 1g로 두면 PDF 화면이 쓸 사진 크기가 메모리 때문에 1080 이하로 정해져 버린다. 2g는 통과하는 덱이 더 늘지 않는데 4GB 몫에서 남는 것이 0.1GB로 줄어 MySQL이 커질 자리가 없다. 1280m도 통과했지만 상한의 82~87%를 써서, 응답이 멈추는 구간(90% 안팎부터 관찰)에 너무 가깝다.
  - 감수한 것: 1g보다 0.5GB를 더 쓴다. PDF 화면이 1080 크기를 쓰기로 하면 1g로 낮출 수 있다(상한의 56%). 이미지 300장을 모두 큰 크기로 넣는 덱은 재지 않았다.
  - 측정 환경과 한계: 맥(arm64) Docker Desktop, `gotenberg/gotenberg:9.11-chromium`, 스왑 없음, 합성 이미지(WebP 품질 80)를 파일로 직접 넘겼다. 컨테이너 안에서 cgroup 값을 0.2초 간격으로 읽었고, 조건마다 1~6회 쟀다(파일 캐시를 비우고 시작한 것이 기본이고, 2048 덱의 일부 회차만 비우지 않았다). 서버가 아니고 실제 사진도 아니므로, PDF 기능을 만들 때 서버에서 [성능 측정 계획](docs/perf-plan.md) 8번으로 다시 재고 값을 조정한다.

### CI: PR마다 빌드와 테스트
- [ci.yml](.github/workflows/ci.yml)이 PR과 `main` push마다 `./gradlew build`를 돌린다. 테스트는 로컬과 똑같이 Testcontainers로 실제 MySQL, Redis, MinIO, Gotenberg를 띄운다.
- job 이름은 `build`로 고정한다. `main` 보호 규칙의 필수 체크가 이 이름을 가리킨다.
- 워크플로 권한은 읽기 전용(`contents: read`)이고, 같은 브랜치에 새 커밋이 오면 이전 실행을 취소한다. 실패하면 테스트 리포트를 내려받을 수 있게 올린다.

## AI 코딩 도구 활용
- Claude Code가 Issue 단위로 구현해 브랜치를 올리고, 사람이 읽고 고친 뒤 PR을 연다([CLAUDE.md](CLAUDE.md) "Issue 구현 절차").
- #2에서 맡긴 것: 버전 조사, WebP 라이브러리 후보 비교와 실험(jar 내부 확인, 컨테이너 실행, 타임아웃 시험), 호환성 테스트 작성.
- 직접 판단한 것: WebP 라이브러리, MinIO 대체 이미지, 첫 마이그레이션 내용, 패키지 이름.
