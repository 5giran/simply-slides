# Simply Slides

휴대폰으로 빠르게 직접 만드는 발표자료. 발표를 잘하는 사람의 구성 원칙(한 페이지에 하나의 강조)을 서비스 규칙으로 강제한다.

- 기획 문서: [제품 규칙](docs/spec.md) · [ERD](docs/erd.md) · [API](docs/api.md) · [완료 조건](docs/acceptance.md) · [성능 측정 계획](docs/perf-plan.md)
- 작업 규칙: [CLAUDE.md](CLAUDE.md)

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

`.env`의 MySQL 비밀번호는 volume을 처음 만들 때만 적용된다. 나중에 바꾸려면 `docker compose down -v`로 volume을 지우고 다시 띄운다.

## 운영 서버

```
사용자 → Cloudflare(DNS·프록시·HTTPS) → Lightsail 방화벽(443은 Cloudflare 대역만) → Nginx(443) → 앱(8080)
                                                                              └ /actuator/health만 → 앱 관리 포트(8081)
GitHub Actions: build → image(GHCR, amd64·arm64) → deployed(/version 확인)
서버: 1분마다 GHCR의 main 이미지를 확인해 바뀌었으면 교체 · 매일 04:00 MySQL 덤프 → R2 백업 버킷
```

| 파일 | 하는 일 |
|---|---|
| [deploy/compose.prod.yaml](deploy/compose.prod.yaml) | `compose.yaml` 위에 덮어쓰는 운영 설정. GHCR 이미지, 바깥 포트는 nginx 443 하나, 컨테이너별 메모리 상한 |
| [deploy/nginx/](deploy/nginx) | TLS, Cloudflare 실제 IP 복원, 경로 규칙, 본문 상한. Cloudflare 대역은 `update-cloudflare-ips.sh`로 다시 받는다 |
| [deploy/server/setup.sh](deploy/server/setup.sh) | 새 서버를 한 번 준비한다(여러 번 실행해도 같다) |
| [deploy/server/deploy.sh](deploy/server/deploy.sh) | 새 이미지로 교체, 헬스체크 실패 시 직전 커밋으로 되돌림 |
| [deploy/backup/](deploy/backup) | `backup.sh`(덤프 → R2), `restore.sh`(R2 → MySQL) |

### 서버 준비 (처음 한 번)

```bash
curl -fsSL https://raw.githubusercontent.com/5giran/simply-slides/main/deploy/server/setup.sh -o setup.sh
less setup.sh && sudo bash setup.sh
# 출력되는 "남은 일"을 한다: /opt/simply-slides/.env와 backup.env 채우기(권한 600), certs/에 Cloudflare 원본 인증서
sudo -u deploy /opt/simply-slides/repo/deploy/server/deploy.sh   # 첫 배포. 이후는 타이머가 한다
```

### 배포와 되돌리기

```bash
journalctl -u simply-slides-deploy -n 50                        # 배포 기록
sudo -u deploy /opt/simply-slides/repo/deploy/server/deploy.sh <SHA>   # 그 커밋으로 되돌리고 자동 배포를 멈춤
sudo -u deploy rm /opt/simply-slides/state/hold                 # 자동 배포 다시 켜기
sudo -u deploy rm /opt/simply-slides/state/failed               # 실패해서 건너뛴 커밋을 다시 시도
```

### Lightsail 방화벽
- 443(TCP): Cloudflare 대역에만 연다. IPv4와 IPv6 규칙이 따로 있어서 둘 다 넣는다. 대역 목록은 [cloudflare-ips.conf](deploy/nginx/cloudflare-ips.conf)와 같다.
- 22(TCP): 모든 IP에 연다. 로그인은 키로만 되고(비밀번호·root 로그인 끔), OpenSSH 보안 업데이트는 자동으로 받는다. 처음에는 관리자 IP에만 열었다가 바꿨다(아래 "작업 장소가 바뀌면 SSH가 막혔다"). 배포는 서버가 받아 가므로 SSH를 쓰지 않는다.
- 그 밖의 포트는 열지 않는다. compose도 nginx 443 말고는 호스트에 포트를 열지 않는다(Docker가 연 포트는 ufw를 우회하므로 포트를 열지 않는 것이 1차 방어, 호스트 밖 방화벽이 2차 방어).

### 백업과 복구
- 매일 04:00(KST) `backup.sh`가 `mysqldump --single-transaction`을 gzip으로 압축해 R2 백업 전용 버킷 `mysql/simply_slides-{UTC 시각}.sql.gz`에 올린다. 30일이 지난 파일은 버킷의 수명 주기 규칙이 지운다.
- 이미지·PDF는 처음부터 R2에 있어서 DB만 백업한다.

복구 순서(새 서버 기준)

1. 위 "서버 준비"에서 첫 배포 전까지 한다(`.env`, `backup.env`, 인증서).
2. `sudo -u deploy /opt/simply-slides/repo/deploy/backup/restore.sh latest` — R2에서 가장 최근 백업을 받아 MySQL을 띄우고 되살린다. 날짜를 고르려면 파일 이름을 준다.
3. `sudo -u deploy /opt/simply-slides/repo/deploy/server/deploy.sh` — 앱을 띄운다. 이미 배포된 서버에서 복구했다면 `restore.sh`가 같은 이미지로 앱을 다시 띄운다.
4. Cloudflare DNS의 A 레코드를 새 서버 IP로 바꾸고, 기존 덱을 편집 링크와 공유 링크로 열어 본다.

복구 연습 기록

| 날짜 | 어디서 | 데이터 | 걸린 시간 |
|---|---|---|---|
| 2026-12-03 | 로컬(맥, Docker Desktop). R2 대신 MinIO, 빈 volume에서 시작 | 임시 테이블 20만 행, 덤프 105MB(압축 6.5MB) | 내려받기 + MySQL 초기화 + 가져오기 9초. 체크섬 일치, 이모지 그대로 |
| (예정) | 실서버(Lightsail), R2 | 운영 데이터 | (채울 자리) |

- 도메인 테이블이 아직 없어서 임시 테이블로 쟀다. 반복 문자열이라 압축률이 실제보다 높다. 걸린 시간은 덤프 크기(105MB)에 더 좌우된다.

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

## 배포·운영 중 겪은 문제

### 새 AWS 계정에서 서울 리전을 쓸 수 없었다
- 문제: 새 계정은 가입 주소 국가 기준으로 리전 하나만 허용되어 서울에 Lightsail 인스턴스를 만들 수 없었다.
- 해결: 조직의 고급 기능을 활성화하고, 관리 계정의 리전 제한 SCP(`RegionFloor`)에 서울(`ap-northeast-2`)을 추가한 뒤, 콘솔에 표시할 리전 설정까지 바꿨다.

### 배포 뒤 nginx가 설정 파일을 찾지 못했다
- 문제: 배포 스크립트를 로컬에서 시험할 때, 되돌리기 단계에서 `nginx -s reload`가 `/etc/nginx/nginx.conf`를 열지 못하고 실패했다.
- 원인: nginx 설정을 파일 하나씩 bind mount했다. `git checkout`은 파일을 고쳐 쓰지 않고 지운 뒤 새로 만들어서, 컨테이너는 지워진 옛 파일(inode)을 계속 가리켰다.
- 해결: 설정 폴더(`deploy/nginx`)를 통째로 연결하고 `nginx -c`로 그 안의 파일을 읽게 했다. 폴더 연결은 안의 파일이 바뀌어도 새 파일을 본다. 배포 때 `nginx -t`로 검사한 뒤 reload한다.

### 앱 접근 로그에 nginx 주소가 찍혔다
- 문제: 앱은 `X-Forwarded-For`로 클라이언트 IP를 복원했는데(`getRemoteAddr()`가 실제 IP), Tomcat 접근 로그의 `%a`는 nginx 주소였다.
- 해결: `server.tomcat.accesslog.request-attributes-enabled=true`. 이 값이 꺼져 있으면 접근 로그는 `RemoteIpValve`가 바꾼 값이 아니라 연결 주소를 쓴다.
- 같이 겪은 것: 관리 포트의 접근 로그는 파일 이름 앞에 `management_`를 붙여 `/dev/management_stdout`을 열려다 실패했다. Spring Boot 4에서 이 설정 이름은 `management.server.tomcat.accesslog.prefix`다(3.x의 `management.server.accesslog.prefix`는 적용되지 않았다).

### 작업 장소가 바뀌면 SSH가 막혔다
- 문제: 22번을 관리자 IP 하나에만 열었다. 작업 장소(와이파이)를 옮기자 공인 IP가 바뀌어 SSH 접속이 시간 초과로 끊겼다. 사이트는 정상이었다.
- 해결: 22번을 모든 IP에 열고 키 로그인만 받는다. 고려한 대안은 장소를 옮길 때마다 방화벽 규칙을 바꾸는 것(매번 AWS 로그인이 필요하다), Tailscale 같은 사설망으로만 SSH를 받는 것(22번이 인터넷에 보이지 않아 더 안전하지만 계정과 구성 요소가 하나씩 늘어난다)이었다. 서버 한 대 규모에서는 키 로그인과 자동 보안 업데이트로 충분하다고 봤다.
- 감수한 것: 로그인 시도 봇이 로그에 쌓인다. OpenSSH에 원격 취약점이 나오면 패치가 깔리기 전까지 노출된다.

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

### 인증: 토큰이 곧 권한 (#5)
- 로그인이 없다. 덱을 만들면 편집 토큰과 공유 토큰을 응답으로 한 번만 내려 주고, DB에는 SHA-256 해시만 둔다([Tokens](src/main/java/com/simplyslides/auth/Tokens.java)).
- 토큰은 `SecureRandom` 32바이트(256비트)를 패딩 없는 Base64 URL 방식으로 쓴 43글자다.
  - 왜 256비트: 명세의 하한은 128비트다. 두 배로 잡아도 드는 것이 글자 21개뿐이다.
  - 왜 bcrypt가 아닌가: 느린 해시는 사람이 고른 비밀번호처럼 추측할 수 있는 값을 지키려는 것이다. 무작위 256비트는 추측할 수 없다. SHA-256은 값이 항상 같아서 유니크 인덱스로 바로 찾는다. 원문끼리 비교하는 코드가 없으니 비교 시간으로 값이 새는 문제도 없다.
- 편집 API는 단수 경로(`/api/deck/...`)이고 경로에 덱 ID가 없다. [필터](src/main/java/com/simplyslides/auth/EditTokenAuthenticationFilter.java)가 `Authorization` 헤더의 토큰을 해시해 덱을 찾고, 그 덱이 요청의 대상이 된다. "토큰은 맞는데 다른 덱의 ID"라는 경우가 생기지 않는다.
  - 이 조회가 덱 조회의 첫 쿼리다. 컨트롤러는 필터가 읽은 덱을 그대로 받아서 다시 읽지 않는다.
- Security 필터에서 나가는 401도 다른 에러와 같은 모양이다. 필터는 컨트롤러보다 앞에서 돌아서 `GlobalExceptionHandler`를 저절로 거치지 않는다. 그래서 [진입점](src/main/java/com/simplyslides/auth/ProblemAuthenticationEntryPoint.java)이 같은 예외 처리기(`HandlerExceptionResolver`)에 예외를 넘긴다. 에러 JSON을 만드는 코드는 한 곳이다.
- "편집 링크 새로 만들기"는 저장된 해시를 바꾼다. 예전 토큰은 그 순간부터 어떤 덱도 찾지 못한다. 덱 내용이 바뀐 것이 아니라서 덱 버전은 올리지 않는다.
- 감수한 것: 토큰을 잃으면 복구할 수 없다(서버에도 원문이 없다). 편집 요청마다 DB 조회가 한 번 있다.
- 세션 없음(stateless): 권한은 요청마다 토큰으로 판단한다. 서버가 로그인 상태를 기억하지 않으니 재시작하거나 서버를 늘려도 깨질 것이 없다.
- CSRF 끔: CSRF는 브라우저가 쿠키를 자동으로 붙여 보내는 점을 노린 공격이다. 이 서비스는 쿠키로 인증하지 않고 화면이 토큰을 `Authorization` 헤더에 직접 넣는다. 다른 사이트가 사용자 권한으로 요청을 만들 수 없으므로 막을 대상이 없다.
- 로그인이 없으므로 Spring Security가 기본 사용자와 임시 비밀번호를 만드는 자동 설정도 껐다.

### 동시 수정: 덱 버전 하나를 조건부 UPDATE로 올린다 (#7)
- 덱이나 슬라이드를 바꾸는 모든 요청은 다른 변경보다 먼저 이 한 문장을 실행한다([DeckVersionUpdater](src/main/java/com/simplyslides/deck/DeckVersionUpdater.java)).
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
- 확인: 같은 버전의 순서 변경 두 개를 동시에 보내기를 20번 되풀이해, 매번 200 하나와 412 하나이고 순서가 0부터 이어지는지 본다([ConcurrentEditTests](src/test/java/com/simplyslides/deck/ConcurrentEditTests.java)).
- 감수한 것
  - 버전이 덱 단위라서, 두 탭이 서로 다른 슬라이드를 고쳐도 나중 저장은 412다. 편집자가 한 명인 서비스라 충돌이 드물고, 화면은 다시 읽고 재시도하면 된다.
  - 같은 덱의 수정은 줄을 선다. 트랜잭션이 짧고(슬라이드 최대 100장) 덱이 다르면 서로 기다리지 않는다.

### 순서 변경: 구간을 한 칸씩 미는 UPDATE 한 문장 (#7)
- 순서는 0부터 빈틈없이 이어지는 정수다. 0은 앞표지, 마지막은 뒷표지.
- 끼워 넣기, 삭제, 순서 변경이 같은 문장을 쓴다([SlideRepository](src/main/java/com/simplyslides/slide/SlideRepository.java)).
  ```sql
  UPDATE slide SET position = position + ? WHERE deck_id = ? AND position BETWEEN ? AND ?   -- 첫 ?는 +1 또는 -1
  ```
  예) `[앞, A, B, C, 뒤]`에서 C(3번)를 1번으로: 1~2번(A, B)을 +1 → C를 1로 → `[앞, C, A, B, 뒤]`.
- 트랜잭션 하나에 문장 순서는 항상 같다: 덱 버전 올리기(덱 행 잠금) → 옮길 슬라이드 읽기 → 구간 밀기 → 옮길 슬라이드의 순서 쓰기. 모든 변경이 덱 행을 먼저 잠그므로 잠금 순서가 엇갈려 생기는 교착이 없다.
- 미는 도중에는 같은 순서가 잠깐 둘이 된다. MySQL은 유니크 제약을 행마다 바로 검사하므로 `(deck_id, position)`을 유니크로 두면 이 문장이 실패한다. 그래서 일반 인덱스로 두고, 일관성은 위의 덱 행 잠금이 지킨다.
- 고려한 대안: 순서 값을 띄엄띄엄 두기(1000, 2000, …)나 분수 순서는 옮길 때 한 행만 고치면 된다. 대신 사이가 다 차면 다시 매기는 코드가 필요하고 "0은 앞표지, 마지막은 뒷표지" 같은 불변식을 값으로 확인하기 어렵다. 덱당 100장이라 미는 행이 최대 98개여서 단순한 쪽을 골랐다.
- 표지는 옮길 수 없고, 표지 자리(0번과 마지막)로도 옮길 수 없다. 둘 다 400 `COVER_SLIDE_LOCKED`다.

### 슬라이드 내용: 모양은 레이아웃마다 record, 규칙은 한 곳 (#6)
- 내용은 JSON 한 칸에 둔다([ERD](docs/erd.md)). DB가 규칙을 검사하지 못하므로 저장 직전에 서버가 검사한다.
- 모양: 레이아웃 하나에 record 하나([SlideContent](src/main/java/com/simplyslides/slide/SlideContent.java)).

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
- 규칙: [LayoutRules](src/main/java/com/simplyslides/slide/LayoutRules.java)의 `switch` 하나에 위 표와 같은 순서로 적었다. 레이아웃이 강조를 정하므로 규칙은 "필수 칸이 찼나"뿐이다.
  - `SlideContent`가 sealed 타입이라, 레이아웃을 더하고 규칙을 빠뜨리면 컴파일이 되지 않는다.
  - DB 없이 내용만으로 판단해서 단위 테스트로 확인한다. "이 덱의 이미지인가"만 DB가 필요해서 서비스가 쿼리 한 번으로 따로 확인한다.
- 고려한 대안: 칸마다 검증 애너테이션(`@NotBlank` 등)을 붙이면 규칙이 record 8개에 흩어지고, `TEAM_MEMBER_LIMIT`·`INVALID_CROP`처럼 code가 다른 규칙은 어차피 따로 써야 한다. 모든 레이아웃이 같은 칸 묶음을 쓰는 모양은 타입 하나로 끝나지만, 레이아웃에 없는 칸이 섞여 저장된다.
- 요청에 레이아웃에 없는 칸이 있으면 버린다. 레이아웃을 바꾸면 남는 칸이 저장되지 않는다.
- 글자는 HTML로 해석하거나 바꾸지 않고 받은 그대로 저장하고 돌려준다. 글자 수는 규칙으로 막지 않는다. 저장 안전용 상한만 둔다(슬라이드 한 장의 내용 JSON 50,000자, 덱 제목 200자).
- 내용은 통째로 바꾼다(PUT). 응답에는 저장된 JSON을 다시 해석하지 않고 그대로 넣는다.
- 감수한 것: 내용 모양을 바꾸면 이미 저장된 JSON을 옮기는 일이 SQL 마이그레이션이 아니라 코드의 몫이 된다.

### 공유 조회: ETag로 다시 읽기를 줄인다 (#11)
- ETag는 `"{덱 버전}-{덱 이미지의 마지막 상태 변경 시각}"`이다([SharedDeckHead](src/main/java/com/simplyslides/deck/SharedDeckHead.java)).
  - 왜 덱 버전만 쓰지 않나: 이미지 처리가 끝나도 덱 버전은 오르지 않는다(편집 중 저장이 412가 되지 않게). 그런데 공유 화면의 내용은 달라진다(처리 중 → 이미지). 그래서 이미지 쪽 변화를 따로 넣는다.
- 첫 쿼리 하나가 덱 한 건과 이미지 집계(`MAX(status_changed_at)`)를 함께 읽는다. `If-None-Match`와 같으면 슬라이드를 읽지 않고 본문 없이 304를 돌려준다.
- `Cache-Control: no-cache`를 직접 붙인다. 붙이지 않으면 Spring Security의 기본값(`no-store`) 때문에 브라우저가 응답을 저장하지 않아서 `If-None-Match`를 보낼 일이 없다. `no-cache`는 "저장하되 쓸 때마다 물어보라"는 뜻이다.
- 응답의 `images`에는 슬라이드가 실제로 쓰는 이미지만 넣는다. 올리기만 하고 쓰지 않은 사진의 주소가 공유 링크로 나가지 않는다.
- 크기별 이미지 주소는 저장하지 않고 내용 해시와 원본 가로 크기로 계산한다(`{해시}/{가로}.webp`, 원본보다 큰 크기는 없다).
- 틀린 공유 토큰은 401이 아니라 404다. 응답에 편집 토큰, 해시, 덱 버전은 없다.
- 쿼리 수는 아래 "성능 측정"에 있다.

### 화면: 프레임워크 없이, 그리기는 순수 함수 하나 (#15 #16)
- 화면은 정적 파일([static/](src/main/resources/static))과 REST API만 쓴다. 서버 템플릿, 번들러, 빌드 단계가 없다. 서버는 확장자 없는 화면 주소(`/e`, `/p/{shareToken}`)를 HTML 파일로 넘겨 줄 뿐이다([WebConfig](src/main/java/com/simplyslides/common/config/WebConfig.java)).
- 슬라이드 그리기는 [slide-render.js](src/main/resources/static/js/slide-render.js)의 `slideTree(슬라이드 데이터)` 하나다. 편집, 전체보기 썸네일, 레이아웃 고르기의 미리보기, 재생, 공유 보기가 모두 이 함수를 쓴다.
  - 이 함수는 DOM을 만들지 않고 `{ tag, attrs, children }` 트리만 돌려준다. 그래서 브라우저 없이 `node --test`로 "제목 칸이 강조된다, 빈 칸은 재생 화면에 없다" 같은 문장을 그대로 시험한다.
  - 트리를 실제 요소로 바꾸는 곳은 [dom.js](src/main/resources/static/js/dom.js)의 `toDom` 한 곳이고, 글자는 `createTextNode`로만 넣는다. 사용자 글자가 HTML로 해석될 길이 구조에 없다. 문자열을 HTML로 해석하는 API를 쓰는 파일이 생기면 테스트([no-html-sinks.test.js](src/test/js/no-html-sinks.test.js))가 실패한다.
- 화면마다 상태 객체 하나(`state`)와 `view(state)` 하나를 두고, 상태를 바꾼 뒤 `render()`로 통째로 다시 그린다. 덱 하나는 100장까지라 차이를 계산해 고치는 층이 필요 없다고 봤다.
  - 예외 하나: 글자 칸을 고친 직후에는 그 칸만 바꾼다. 통째로 다시 그리면 그 순간 누른 다른 칸이 사라져 누르기가 무시된다.
- 슬라이드 크기는 CSS 컨테이너 단위(`cqi` = 슬라이드 폭의 1%)로 적는다([slide.css](src/main/resources/static/css/slide.css)). 2열 썸네일이든 전체 화면이든 같은 비율로 그려지고, JS가 크기를 재서 확대·축소하지 않는다.
- 스크립트와 스타일은 모두 파일로 둔다. HTML에 인라인 스크립트·스타일이 없고 `style` 속성도 쓰지 않아서(`toDom`이 거부한다), 보안 헤더(CSP)를 붙일 때 예외를 둘 필요가 없다.
- 감수한 것: 컴포넌트 단위 상태나 부분 갱신이 없다. 화면이 더 복잡해지면 프레임워크로 옮긴다. 그때 `slideTree`와 API 모듈은 그대로 쓰도록 DOM과 떼어 두었다.

### 화면: 수정 요청은 한 줄로 세우고, 412는 다시 읽는다 (#15)
- 수정마다 덱 버전이 오르고 다음 수정은 새 버전을 `If-Match`로 보내야 한다. 칸을 연달아 고치면 앞 응답을 받기 전에 다음 요청이 나가 내 요청끼리 412가 난다. 그래서 수정 요청을 줄(Promise 하나)에 세워 하나씩 보낸다([edit.js](src/main/resources/static/js/edit.js) `mutate`).
- 화면은 응답을 기다리지 않고 먼저 고친다. 실패하면(412, 400 규칙 위반, 연결 끊김) 서버에서 덱을 다시 읽어 실제 상태로 되돌리고 이유를 알린다. 그때 줄에 남아 있던 요청은 예전 화면을 바탕으로 만든 것이라 보내지 않는다.
- 감수한 것: 412가 나면 방금 고친 글자는 사라진다. 두 사람의 수정을 합치지 않는다(서버도 덱 버전 하나만 본다).
- 화면의 검사는 안내용이다. 구성원 7명째는 보내기 전에 "다음 장에 이어 만들까요?"를 묻지만, 묻지 않고 보내도 서버가 400으로 막는다.

### 화면: 토큰을 두는 곳 (#15)
- 편집 링크는 `/e#{편집 토큰}`이다. `#` 뒤는 브라우저가 서버로 보내지 않아서 접속 로그, 프록시, Referer에 남지 않는다. API에는 `Authorization` 헤더로만 보낸다.
- 이 기기에서 만들거나 연 덱은 브라우저 저장소(localStorage)에 기억해 홈 목록으로 보여 준다. 토큰 원문은 서버에 없으므로(해시만 저장) 링크를 잃으면 되찾을 수 없다고 만들 때 알린다.
- 공유 링크는 읽기만 허용하므로 경로(`/p/{shareToken}`)에 둔다. 화면 파일은 누구에게나 같고, 토큰이 맞는지는 화면이 부르는 `GET /api/p/{shareToken}`이 판단한다.

### 정적 파일: 저장하되 쓸 때마다 확인한다 (#15)
- `spring.web.resources.cache.cachecontrol.no-cache=true`. Spring Security의 기본값(`no-store`)이면 화면을 열 때마다 JS, CSS, 글꼴(2MB)을 전부 다시 받는다. `no-cache`는 저장해 두고 `If-Modified-Since`로 물어 바뀌지 않았으면 304만 받는다.
- 왜 긴 캐시(`max-age`)가 아닌가: 빌드 단계가 없어 파일 이름에 내용 해시를 붙이지 않는다. 길게 저장하면 배포 뒤에도 예전 JS가 남는다.
- 감수한 것: 파일마다 확인 요청이 한 번씩 간다.
- 글꼴(Pretendard)은 우리 서버가 준다. 화면이 다른 서버로 요청을 보내지 않는다.

### 재생: 모듈 하나, 스크롤 보기는 화면 밖을 나중에 그린다 (#16)
- 편집 화면의 [재생]과 공유 보기가 [player.js](src/main/resources/static/js/player.js) 하나를 쓴다. 공유 보기는 종료할 곳이 없어 종료 버튼만 없다.
- 슬라이드 폭은 CSS 한 줄(`min(화면 폭, 남는 높이 × 16/9)`)로 정한다. 세로로 들면 폭에 꽉 차서 가운데에 놓이고, 가로로 돌린 휴대폰에서는 버튼 줄을 오른쪽에 세로로 두어 슬라이드가 화면 높이를 다 쓴다.
- 스크롤 보기는 시작하는 장의 앞뒤 한 장만 바로 그리고, 나머지는 `content-visibility: auto`로 화면에 가까워질 때 그린다. 그리기 전에도 `contain-intrinsic-size`로 슬라이드 높이만큼 자리를 잡아 스크롤 위치가 밀리지 않는다.
- 아직 없는 것: 이미지 미리 불러오기와 대표 색 자리. 이미지 기능과 함께 넣는다.

### 화면 테스트: Node 내장 러너 (#15 #16)
- 순수 함수(그리기, 내용 고치기, 순서 바꾸기, 이 기기의 덱 목록)는 `node --test`로 시험한다([src/test/js](src/test/js)). 의존성 설치가 없고(`node_modules` 없음), Gradle `check`에 묶어 `./gradlew build` 한 번으로 서버 테스트와 함께 돈다.
- 정적 파일이 실제로 나가는지(화면 경로, 형식, 캐시 헤더, 인라인 스크립트 없음)는 서버 쪽 테스트([StaticPagesTests](src/test/java/com/simplyslides/web/StaticPagesTests.java))가 본다.
- 감수한 것: 빌드에 Node가 필요해진다. 누르기·길게 누르기·스와이프처럼 브라우저에서만 일어나는 것은 자동 테스트가 없고 손으로 확인했다.

### compose: 호스트 포트는 app만 연다
- [compose.yaml](compose.yaml)에서 `ports`가 있는 서비스는 app 하나다. 운영([compose.prod.yaml](deploy/compose.prod.yaml))에서는 app의 포트도 닫고 nginx 443만 연다. MySQL, Redis, MinIO, Gotenberg는 compose 내부 네트워크에서 서비스 이름으로만 접근된다.
- 왜: Gotenberg는 받은 주소를 그대로 여는 브라우저라서 바깥에 열리면 내부망을 들여다보는 통로(SSRF)가 된다. DB와 Redis도 앱 말고는 접속할 이유가 없다.
- 앱은 `healthcheck` + `depends_on: service_healthy`로 MySQL과 Redis가 준비된 뒤에 시작한다. MySQL은 `127.0.0.1`(TCP)로 확인한다. 첫 실행 때 초기화용 임시 서버는 소켓만 열어서, 소켓으로 확인하면 준비 전에 통과하기 때문이다.
- 접속 정보와 비밀번호는 `.env` → 환경 변수로만 들어온다. `application.properties`와 `compose.yaml`에는 적지 않는다.

### 메모리 상한은 컨테이너별로 건다
- app과 Gotenberg에 각각 `mem_limit`을 건다. Gotenberg는 `memswap_limit`도 같은 값으로 걸어 스왑을 막는다. 값은 `.env`에 있다([.env.example](.env.example)).
- 왜: 크롬은 JVM 힙 밖에서 메모리를 써서 `-Xmx`로 막을 수 없다. 컨테이너를 나누고 상한을 걸면, 렌더링이 상한을 넘겨도 그 영향이 Gotenberg 컨테이너 안에서 끝나고 API 서버와 DB는 계속 응답한다.
- 상한을 넘기면 일어나는 일(직접 잰 결과): 컨테이너 안의 크롬 프로세스만 강제 종료되고 Gotenberg는 그 요청에 503을 돌려준다. 컨테이너는 계속 떠 있고 다음 요청은 정상 처리됐다. `restart`는 Gotenberg 자체가 죽어 컨테이너가 내려가는 경우를 위한 것이다.
- 스왑을 막은 이유: `mem_limit`만 걸면 RAM만 묶인다. 호스트에 스왑이 있으면 넘친 몫이 스왑으로 가서, 상한을 넘는 요청이 실패하는 대신 느리게 성공했다(1GB 상한에서 스왑 325MiB 사용). 한 서버에서 DB와 앱이 함께 돌므로 상한은 스왑까지 포함해 지켜져야 하고, 실패는 503으로 빨리 드러나는 편이 원인을 찾기 쉽다.
  - 감수한 것: 상한을 넘는 덱은 느리게라도 성공할 기회가 없다.
- 잴 때 본 예외: 필요한 메모리가 상한과 비슷하면 크롬이 바로 종료되지 않고, Gotenberg 전체가 1분 넘게 응답하지 않다가 회복했다. 그래서 앱 쪽 렌더링 타임아웃이 따로 필요하다.
- app은 컨테이너 상한과 JVM 힙 상한을 따로 둔다. 힙 밖 메모리(스레드 스택, 클래스 정보)와 cwebp 프로세스가 쓸 몫이 필요하다.
- 상한 값을 고른 이유
  - 서버는 Lightsail 4GB(메모리 3.8GB) 한 대다. 컨테이너 상한 합계를 3GB 아래로 두고 나머지를 OS·Docker·백업 작업 몫으로 남긴다.

    | 컨테이너 | 상한 | 근거 |
    |---|---|---|
    | app | 1g (힙 512m) | [성능 측정 계획](docs/perf-plan.md)의 측정 조건 |
    | Gotenberg | 1g | 아래 측정. PDF에는 1080 사진을 쓴다 |
    | MySQL | 768m (buffer pool 256M) | 빈 DB로 쉬는 상태에서 450MiB 안팎(대부분 performance_schema). 덱 텍스트만 담아 데이터가 256M 안에 들어간다 |
    | Redis | 128m (maxmemory 100mb) | 쉬는 상태에서 21MiB |
    | Nginx | 64m | 쉬는 상태에서 13MiB |

    합계 약 2.9GB, 남는 몫 약 0.8GB. MySQL·Redis·Nginx 상한은 [compose.prod.yaml](deploy/compose.prod.yaml)에, app과 Gotenberg는 `.env`에 있다.
  - Gotenberg는 슬라이드 수 상한(100장)에 사진을 한 장씩 넣은 덱으로 쟀다. "필요한 메모리"는 비울 수 있는 파일 캐시를 뺀 값이다.

    | 100장 덱의 사진 크기 | 필요한 메모리 | 1g | 1536m | 렌더링 시간 | PDF 크기 |
    |---|---|---|---|---|---|
    | 2048x1152 | 1,113MiB | 실패(503) 2/2 | 성공 6/6 | 16.5초 | 208MB |
    | 1920x1080 | 1,049MiB | 실패 2/2 | 성공 2/2 | 14.3초 | 170MB |
    | 1280x720 | 695MiB | 성공 1/1 | | 4.0초 | 42MB |
    | 1080x608 | 576MiB | 성공 1/1 | | 2.7초 | 24MB |

    사진 3장씩 300장(덱당 이미지 수 상한, 1080x608)을 넣은 100장 덱은 714MiB가 필요했고 1g와 1536m 모두에서 성공했다.
  - 왜 1g인가: PDF에 1080 사진을 쓰기로 해서([spec](docs/spec.md) "PDF 내보내기"), 가장 무거운 덱(100장, 사진 300장)도 상한의 70% 안팎(714MiB)에서 끝난다. 1920 사진을 쓰면 1536m가 필요했는데(100장에서 1g는 2/2 실패), 4GB 서버에서 0.5GB를 더 주면 MySQL과 OS 몫이 빠듯해진다.
  - 감수한 것: PDF의 사진은 화면(1920)보다 작다. 인쇄한 종이와 PDF 보기에서는 차이가 작다.
  - 측정 환경과 한계: 맥(arm64) Docker Desktop, `gotenberg/gotenberg:9.11-chromium`, 스왑 없음, 합성 이미지(WebP 품질 80)를 파일로 직접 넘겼다. 컨테이너 안에서 cgroup 값을 0.2초 간격으로 읽었고, 조건마다 1~6회 쟀다(파일 캐시를 비우고 시작한 것이 기본이고, 2048 덱의 일부 회차만 비우지 않았다). 서버가 아니고 실제 사진도 아니므로, PDF 기능을 만들 때 서버에서 [성능 측정 계획](docs/perf-plan.md) 8번으로 다시 재고 값을 조정한다.

### CI: PR마다 빌드와 테스트
- [ci.yml](.github/workflows/ci.yml)이 PR과 `main` push마다 `./gradlew build`를 돌린다. 테스트는 로컬과 똑같이 Testcontainers로 실제 MySQL, Redis, MinIO, Gotenberg를 띄운다.
- job 이름은 `build`로 고정한다. `main` 보호 규칙의 필수 체크가 이 이름을 가리킨다.
- 워크플로 권한은 읽기 전용(`contents: read`)이고, 같은 브랜치에 새 커밋이 오면 이전 실행을 취소한다. 실패하면 테스트 리포트를 내려받을 수 있게 올린다.
- `main` push에서만 `build` 뒤에 `image`(GHCR에 올리기)와 `deployed`(서버 반영 확인)가 돈다. 아래 "배포는 서버가 받아 간다".

### 배포는 서버가 받아 간다 (pull)
- 서버의 systemd 타이머가 1분마다 GHCR의 `main` 이미지를 확인한다. 이미지 라벨(`org.opencontainers.image.revision`)의 커밋 SHA가 지금 배포된 것과 다르면, 저장소를 그 커밋으로 맞추고(compose·nginx 설정) `SHA` 태그 이미지로 컨테이너를 바꾼다.
- CI는 서버에 접속하지 않는다. `deployed` job이 `https://slides.5giran.com/version`이 그 SHA가 될 때까지(최대 10분) 기다려서 배포 성공·실패를 Actions에 남긴다.
- 왜: 서버로 들어오는 배포 경로가 없다. SSH로 밀어 넣으려면 22번 포트를 GitHub Actions 러너 전체(사실상 인터넷 전체)에 열고 SSH 키와 서버 주소를 GitHub에 둬야 한다. 받아 가는 방식이면 GitHub에는 SSH 키도 서버 주소도 없고, 비밀 값이 하나도 없다. 저장소와 패키지가 공개라 서버는 인증 없이 받는다.
- 고려한 대안: SSH push(`authorized_keys`의 `command=`로 배포 스크립트 하나만 허용). 배포 로그가 Actions에 바로 보이는 장점이 있지만 위 이유로 고르지 않았다.
- 실패 처리: `docker compose up --wait`가 헬스체크 통과를 기다린다. 실패하면 직전 SHA로 되돌리고, 실패한 SHA는 자동으로 다시 시도하지 않는다. 이미지는 SHA 태그로 남아 있어 `deploy.sh <SHA>`로 언제든 되돌린다.
- 이미지는 amd64·arm64 두 가지로 만든다. jar는 아키텍처와 무관해서 Gradle 빌드는 러너 플랫폼(`$BUILDPLATFORM`)에서 한 번만 하고, 실행 단계만 아키텍처별로 만든다(arm64를 에뮬레이션으로 Gradle 빌드하면 매우 느리다). Arm 서버로 옮겨도 이미지를 다시 만들 필요가 없다.
- 감수한 것
  - 머지 뒤 반영까지 최대 1분이 더 걸린다. 서버가 1분마다 GHCR에 매니페스트를 묻는다.
  - 서버가 한 대라 교체하는 동안 끊긴다. 로컬에서 같은 스크립트로 잰 결과 헬스 확인 요청이 2.6초 동안 502였다(0.1초 간격). 무중단(두 벌 띄우고 전환)은 4GB 메모리에 앱 두 벌(2g)이 들어가지 않아 하지 않았다.
- 확인(로컬, 레지스트리와 저장소를 로컬로 바꿔 같은 스크립트 실행): 첫 배포 13초, 바뀐 것 없음 → 아무것도 안 함, 새 커밋 → 7초에 교체, 시작하자마자 죽는 이미지 → 실패 후 직전 커밋으로 되돌림·헬스 200, 같은 실패 커밋 → 다시 시도 안 함, SHA 지정 → 되돌리고 자동 배포 멈춤.

### 요청은 Cloudflare를 거쳐야만 닿는다
- 원본 서버의 443은 Lightsail 방화벽에서 Cloudflare 대역에만 열린다. 그래도 IP로 직접 들어온 TLS 접속은 nginx가 인증서를 보여 주지 않고 끊는다(`ssl_reject_handshake`, 이름이 `slides.5giran.com`이 아닌 접속).
- 실제 클라이언트 IP: nginx는 Cloudflare 대역에서 온 요청의 `CF-Connecting-IP`만 믿는다(`set_real_ip_from`). 앱에 넘기는 `X-Forwarded-For`는 복원한 IP 하나로 **덮어쓴다**. 클라이언트가 보낸 값에 이어 붙이면 맨 앞 값을 위조할 수 있다.
- 앱은 고정 IP(172.30.0.10)를 준 nginx가 보낸 `X-Forwarded-For`만 믿는다(Tomcat `RemoteIpValve`의 `internal-proxies`). 같은 네트워크의 다른 컨테이너가 보낸 헤더는 쓰지 않는다.
- 요청 본문 상한 1MB: 이미지는 presigned URL로 R2에 바로 올라가서 API 본문은 JSON뿐이다. 더 큰 본문은 nginx가 413으로 끊어 앱까지 오지 않는다.
- 접근 로그: 앱은 복원한 IP·메서드·상태·시간만 남기고 경로는 남기지 않는다(공유 토큰이 경로에 있다). nginx 로그는 경로를 남기되 `/p/{토큰}`, `/api/p/{토큰}`의 토큰을 `***`로 가린다.
- HTTP→HTTPS 전환은 Cloudflare("Always Use HTTPS")가 한다. 원본은 80번을 열지 않는다.

### actuator는 관리 포트로 분리한다
- 운영 프로필(`prod`)에서 actuator는 8081에만 있고 health와 metrics를 연다. nginx는 `/actuator/health`만 8081로 넘기고 나머지 `/actuator`는 404로 끝낸다. metrics는 서버 안에서만 본다(`docker compose exec app curl localhost:8081/actuator/metrics`).
- 왜: nginx 경로 규칙만으로 막으면 `/x/..;/actuator/metrics`처럼 nginx와 Tomcat이 경로를 다르게 해석하는 요청이 규칙을 빠져나갈 수 있다. 8080에 actuator가 아예 없으면 어떤 경로로도 닿지 않는다.
- 확인: [NginxProxyTests](src/test/java/com/simplyslides/deploy/NginxProxyTests.java)가 운영 nginx 설정 파일을 그대로 nginx 컨테이너에 넣고 `prod` 프로필로 뜬 앱 앞에 세운다(운영과 다른 점은 TLS 없는 서버 블록 하나). health 200, metrics 404(앱 안에서는 200), 경로 우회 5가지가 200이 아님, 위조한 `CF-Connecting-IP`·`X-Forwarded-For` 무시, 1MB 초과 413, 버전 숨김을 확인한다.

### Redis와 MySQL 설정
- Redis: `maxmemory 100mb`, `allkeys-lru`, 저장(RDB·AOF) 끔.
  - 캐시와 요청 횟수 카운터가 같은 Redis에 있다. 가득 차면 가장 오래 쓰이지 않은 키부터 지운다. 공격 중인 IP의 카운터는 요청마다 쓰여서 지워지지 않고, 지워지는 것은 조용한 IP의 카운터와 오래된 캐시다.
  - `noeviction`은 가득 차면 쓰기가 실패해서 요청 횟수 제한 자체가 에러가 된다. `volatile-*`는 TTL 없는 키가 실수로 생기면 그 키가 메모리를 차지한 채 남는다.
  - 저장을 끈 이유: 사라져도 되는 데이터이고, 저장할 때 fork로 메모리가 순간 두 배가 될 수 있어 128m 상한에서 위험하다.
  - 감수한 것: 카운터가 지워지면 그 IP는 그 구간 동안 제한이 풀린다.
- MySQL: `innodb_buffer_pool_size=256M`, `max_connections=50`. 데이터가 작아 buffer pool 안에 모두 들어가고, 연결 수 기본값(151)은 연결마다 메모리를 써서 768m 상한에서 위험하다.

### 스왑 2GB, swappiness 10
- 컨테이너 상한 합계(약 2.9GB)가 RAM(3.8GB)에 가깝다. 순간적으로 넘칠 때 OOM으로 컨테이너가 죽는 대신 느려지게 하려고 스왑 파일 2GB를 둔다. swappiness 10이라 평소에는 거의 쓰지 않는다.
- Gotenberg는 지금처럼 `memswap_limit`으로 스왑을 막는다. PDF 렌더링이 스왑으로 느리게 성공하면 서버 전체가 느려진다.
- 감수한 것: 스왑을 쓰기 시작하면 응답이 느려진다. 그 상태가 길면 상한을 다시 정해야 한다는 신호로 본다.

### 백업: 매일 04:00, 30일 보관
- 시각: 사용자가 가장 적은 새벽 4시(KST). `--single-transaction`이라 덤프하는 동안에도 쓰기를 막지 않는다. 서버가 꺼져 있어 놓친 백업은 켜진 뒤 바로 한다(`Persistent=true`).
- 보관 30일: 한 달 안에 알아챈 실수(잘못 지운 덱 등)는 되돌릴 수 있다. 덤프가 작아 30개를 둬도 R2 무료 용량 안이다.
- 백업 토큰은 백업 버킷 하나에만 권한이 있다. 서버가 뚫려도 이미지 버킷이나 다른 버킷은 건드릴 수 없다. 대신 그 토큰으로 백업을 지울 수는 있다.
- 도구: rclone을 컨테이너로 실행한다(서버에 설치하지 않음). 접속 값은 `backup.env`에서 `--env-file`로만 넘겨 명령줄에 비밀 값이 남지 않는다.

## 성능 측정

측정 계획은 [perf-plan.md](docs/perf-plan.md)에 있다. 번호는 그 문서의 번호다.

### 4. 덱 조회 쿼리 수 (N+1)
1. 무엇을 바꿨나: 이미지를 슬라이드마다 읽던 것을 덱 기준으로 한 번에 읽게 했다. 덱 이미지와 파일을 조인한 쿼리 하나로 가져와 메모리에서 슬라이드와 맞춘다([DeckReader](src/main/java/com/simplyslides/deck/DeckReader.java), 커밋 `perf: 덱 조회 쿼리 수를 슬라이드 수와 무관하게 3개로 고정`).
2. 조건: 슬라이드 10 / 50 / 100장 덱. 구성원 페이지 1장(6명, 사진 포함), 나머지 슬라이드의 절반에 서로 다른 사진 한 장씩. 요청 하나가 실행한 SQL 문장 수를 Hibernate 통계로 센다([DeckQueryCountTests](src/test/java/com/simplyslides/deck/DeckQueryCountTests.java)). Testcontainers MySQL 8.4.
3. 개선 전 → 개선 후 (요청 하나당 쿼리 수)

   | 슬라이드 수 (이미지 수) | 공유 조회 `GET /api/p/{shareToken}` | 편집 조회 `GET /api/deck` |
   |---|---|---|
   | 10장 (10장) | 22 → 3 | 13 → 3 |
   | 50장 (30장) | 62 → 3 | 33 → 3 |
   | 100장 (55장) | 112 → 3 | 58 → 3 |

4. 해석
   - 개선 전 공유 조회는 `2 + 이미지 수 × 2`였다. 슬라이드가 가리키는 이미지를 하나씩 읽고(1번), 그 이미지의 파일이 지연 로딩으로 또 읽혔다(1번). 편집 조회는 `3 + 이미지 수`였다(파일 지연 로딩).
   - 개선 후 세 쿼리: 토큰 해시로 덱 한 건, 덱의 슬라이드 전부, 덱의 이미지 전부 + 파일(조인). 테스트가 쿼리 수 3을 고정하므로 나중에 지연 로딩이 다시 끼어들면 빌드가 깨진다.
   - 남은 한계: 공유 조회도 덱의 이미지를 전부 읽은 뒤 쓰는 것만 고른다. 덱당 이미지 상한(300장)이 읽는 양을 묶는다. 응답 시간(k6 p95)은 아직 재지 않았다.

### 5. 공유 조회 ETag/304
1. 무엇을 만들었나: 첫 쿼리(덱 한 건 + 이미지 집계)로 ETag를 만들고, `If-None-Match`와 같으면 슬라이드를 읽지 않고 304를 돌려준다.
2. 조건: 4번과 같은 구성의 슬라이드 50장 덱(이미지 30장). 같은 테스트에서 쿼리 수와 응답 본문 크기를 잰다.
3. 수치

   | | 쿼리 수 | 응답 본문 |
   |---|---|---|
   | 200 (`If-None-Match` 없음) | 3 | 17,611바이트 |
   | 304 (`If-None-Match` 일치) | 1 | 0바이트 |

4. 해석: 바뀌지 않은 덱을 다시 열면 쿼리 2개와 본문 전체를 아낀다. 본문 크기는 압축 전 JSON이다. 응답 시간(k6 p95)은 아직 재지 않았다.

## AI 코딩 도구 활용
- Claude Code가 Issue 단위로 구현해 브랜치를 올리고, 사람이 읽고 고친 뒤 PR을 연다([CLAUDE.md](CLAUDE.md) "Issue 구현 절차").
- #2에서 맡긴 것: 버전 조사, WebP 라이브러리 후보 비교와 실험(jar 내부 확인, 컨테이너 실행, 타임아웃 시험), 호환성 테스트 작성.
- 직접 판단한 것: WebP 라이브러리, MinIO 대체 이미지, 첫 마이그레이션 내용, 패키지 이름.
- 배포·운영에서 맡긴 것: 운영 compose·nginx·배포·백업 스크립트 작성, 로컬 레지스트리로 배포 스크립트 시나리오 시험(교체, 실패 시 되돌림), 빈 volume 복구 연습, 서버 준비 스크립트를 systemd 컨테이너에서 두 번 실행해 결과가 같은지 확인.
- #5·#6·#7·#11에서 맡긴 것: 스키마, 구현, 완료 조건 문장별 테스트, 쿼리 수 측정(개선 전 구현을 먼저 만들어 재고 고쳤다). 검증은 `./gradlew build`와 동시 요청 테스트로 했다.
- #15·#16에서 맡긴 것: 화면 전체(정적 파일), 순수 함수 테스트, Chrome DevTools의 휴대폰 크기 화면에서 한 동작 확인(412 뒤 다시 읽기, 글자가 HTML로 해석되지 않는지, 가로·세로 재생). 이미지와 PDF 화면은 API가 없어 응답 형식을 추측하지 않고 뺐다.
