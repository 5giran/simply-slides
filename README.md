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
- 이미지 태그는 `TestcontainersConfiguration` 한 곳에서만 고정한다(`latest` 금지).
- MinIO와 Gotenberg의 접속 설정(프로퍼티 이름, 클라이언트 빈)은 아직 만들지 않았다. 쓰는 기능(#8 업로드, #14 PDF)에서 정한다.

## AI 코딩 도구 활용
- Claude Code가 Issue 단위로 구현해 브랜치를 올리고, 사람이 읽고 고친 뒤 PR을 연다([CLAUDE.md](CLAUDE.md) "Issue 구현 절차").
- #2에서 맡긴 것: 버전 조사, WebP 라이브러리 후보 비교와 실험(jar 내부 확인, 컨테이너 실행, 타임아웃 시험), 호환성 테스트 작성.
- 직접 판단한 것: WebP 라이브러리, MinIO 대체 이미지, 첫 마이그레이션 내용, 패키지 이름.
