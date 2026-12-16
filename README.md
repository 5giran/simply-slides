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

이미지 저장소는 로컬에서 MinIO다. 브라우저가 MinIO에 파일을 직접 올리므로 MinIO 포트(9000)를 이 컴퓨터에서만 접속되게 연다(`127.0.0.1`). 버킷은 앱이 시작할 때 만든다(`STORAGE_CREATE_BUCKETS=true`, 로컬 전용).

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

### 이미지 저장소(R2) 준비 (처음 한 번)
앱은 버킷을 만들지 않는다(운영에서 `STORAGE_CREATE_BUCKETS`는 꺼져 있다). 아래를 Cloudflare에서 만들고 값을 `/opt/simply-slides/.env`에 넣는다. 변수 이름과 설명은 [env.prod.example](deploy/server/env.prod.example)에 있다.

| 만들 것 | 설정 |
|---|---|
| 비공개 버킷 | 공개 설정 없음. CORS: 서비스 주소(Origin)에서 `PUT`, 헤더 `Content-Type` 허용. 수명 주기 규칙: `uploads/` 접두어는 1일 뒤 삭제(올리다 만 파일 정리) |
| 공개 버킷 | 커스텀 도메인 연결. 이 주소가 `IMAGE_PUBLIC_BASE_URL`이다 |
| R2 API 토큰 | 위 두 버킷에만 객체 읽기·쓰기. 백업 토큰과 따로 만든다 |

- CORS가 필요한 이유: 브라우저가 서비스 주소에서 받은 화면으로 R2 주소에 직접 `PUT`한다. 주소가 달라서 R2가 허락해야 한다. 공개 버킷은 `<img>`로만 읽으므로 CORS가 필요 없다.
- 새 환경 변수가 `.env`에 없으면 compose가 시작 전에 멈춰서(`${변수:?}`) 배포가 실패한다. 실패한 커밋은 자동으로 다시 시도하지 않으므로, 값을 먼저 넣은 뒤에 이 변경을 배포한다.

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

### Gotenberg의 크롬이 `http://app:8080`을 열지 못했다
- 문제: 로컬 compose에서 PDF가 60초 뒤 시간 초과로 실패했다. Gotenberg 로그에는 우리가 넘긴 `http://app:8080/print`가 아니라 `https://app:8080/print`가 허용 목록에 막혔다고 찍혀 있었다.
- 원인: `.app`은 크롬에 "항상 HTTPS로만 여는" 최상위 도메인으로 들어 있다(HSTS preload). compose의 서비스 이름 `app`이 그 도메인으로 읽혀서 크롬이 주소를 https로 바꿨고, 앱은 TLS를 받지 않는다.
- 해결: 앱 컨테이너에 네트워크 별칭 `slides-app`을 주고 크롬에는 그 이름을 넘긴다([compose.yaml](compose.yaml)). 서비스 이름은 nginx와 배포 스크립트가 쓰고 있어 그대로 두었다.
- 테스트에서는 드러나지 않았다. Testcontainers에서는 크롬이 `host.testcontainers.internal`이라는 다른 이름으로 앱을 연다. 운영 compose도 같은 서비스 이름을 쓰므로, 로컬 compose로 한 번 띄워 보지 않았다면 배포한 뒤에 만났을 문제다.

### Gotenberg 기본값 두 가지
- 요청 시간 상한(`API_TIMEOUT`)의 기본값이 30초다. 앱의 렌더링 상한 60초보다 짧아서 그대로 두면 Gotenberg가 먼저 끊는다. 65초로 올려 끊는 쪽이 앱이 되게 했다.
- 크롬은 화면을 열 때 `/favicon.ico`를 스스로 요청한다. 404가 나면 "리소스가 실패하면 PDF를 만들지 않는다"는 조건에 걸려 멀쩡한 화면도 409가 된다. 인쇄 화면에 아이콘 주소를 적어 두었다([print.html](src/main/resources/static/print.html)).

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

### 운영에서만 슬라이드 수정이 412로 실패했다
- 문제: 운영에서 슬라이드 추가·수정이 모두 412 `VERSION_CONFLICT`로 실패했다. 로컬 compose와 테스트에서는 되던 요청이다.
- 원인: Cloudflare가 응답을 압축(brotli)하면서 `ETag: "3"`을 약한 ETag `W/"3"`으로 바꿨다. 화면은 받은 값을 그대로 `If-Match`로 돌려보내는데, 서버는 `"3"` 모양만 읽어서 버전이 다르다고 답했다. 운영에 같은 요청을 직접 보내 `W/`가 붙으면 412, 떼면 201인 것을 확인했다.
- 해결: 서버가 `If-Match`의 `W/`를 떼고 읽는다([DeckETag](src/main/java/com/simplyslides/deck/DeckETag.java)). HTTP 표준에서 `If-Match`는 약한 ETag를 불일치로 보지만, 이 값은 내용을 비교하는 값이 아니라 서버가 준 버전 번호이고 약한 표시는 중간 서버가 붙인 것이라 숫자가 같으면 받는다.
- 로컬과 테스트에는 CDN이 없어서 운영에서만 드러났다.

### main의 이미지 빌드가 Maven Central의 429로 실패했다
- 문제: `main`에 머지한 뒤 `image` job이 실패해 배포가 되지 않았다. 테스트(`build` job)는 통과했다. Docker 안의 Gradle이 플러그인과 의존성을 받다가 Maven Central에서 429(Too Many Requests)를 받았다. 다시 실행한 것까지 18분 동안 네 번이 모두 429였고, 같은 주소를 러너 밖에서 받으면 200이었다.
- 원인: 코드를 두 번 빌드하고 있었다. `build` job이 테스트하며 만든 jar는 버리고, `image` job이 Docker 안에서 처음부터 다시 빌드했다. `build` job은 받은 의존성을 GitHub 캐시에 두지만, Docker 안의 Gradle은 캐시 마운트(`--mount=type=cache`)에 두었다. 러너는 실행마다 새로 떠서 마운트가 늘 비어 있고, `cache-to: type=gha`가 저장하는 것은 레이어이지 캐시 마운트의 내용이 아니다. 그래서 이미지 빌드마다 Gradle 배포판과 의존성을 전부 새로 받았다. 성공한 이전 실행의 로그에도 매번 `Downloading gradle-9.9.3-bin.zip`이 있다.
- 해결: 한 번만 빌드한다. `build` job이 테스트한 jar를 아티팩트로 올리고, `image` job은 그 jar가 든 폴더로 Dockerfile의 `build` 단계를 대신한다([ci.yml](.github/workflows/ci.yml)의 `build-contexts`). 이미지 빌드는 Gradle을 실행하지 않아 Maven Central에 가지 않고, 테스트한 바로 그 jar가 배포된다. Dockerfile의 명령은 그대로라 로컬에서는 전처럼 소스에서 빌드한다.
- 먼저 해 본 것: 의존성 받기를 Docker 레이어로 나눠 레이어 캐시에 실리게 했다. 두 가지가 부족했다.
  - 한 번은 전부 받는 데 성공해야 캐시가 생기는데, 막혀 있는 동안에는 그 한 번이 되지 않는다.
  - 이를 위해 `build.gradle.kts`에 태스크를 추가하자 `build` job의 Gradle 캐시까지 빗나갔다. 캐시 키가 빌드 파일의 해시이고 정확히 같을 때만 복원한다. `build` job도 전부 새로 받다가 429로 실패했다.
- 확인(로컬): CI와 같은 인자(`--platform linux/amd64,linux/arm64 --build-context build=<jar 폴더>`)로 이미지를 만들었다. `build` 단계(JDK 이미지, Gradle)는 실행되지 않고 두 아키텍처 모두 jar만 복사되어 6초에 끝났다(실행 단계의 레이어는 캐시에 있었다).
- 감수한 것
  - 빌드 파일을 바꾸는 PR에서는 `build` job이 의존성을 전부 새로 받는다. 그때 Maven Central이 막혀 있으면 실패한다.
  - Dockerfile만 읽으면 CI가 `build` 단계를 건너뛰는 것이 보이지 않는다. Dockerfile과 ci.yml 양쪽 주석에 적었다. 단계 이름(`build`)이나 jar 경로를 바꾸면 두 파일을 함께 바꿔야 한다.
  - 로컬 이미지는 소스에서 빌드하고 CI 이미지는 테스트한 jar로 만든다. 만드는 길이 둘이다.

### 운영의 모든 화면에서 콘솔에 CSP 오류가 찍혔다
- 문제: 운영의 화면을 브라우저로 열면 콘솔에 `https://static.cloudflareinsights.com/beacon.min.js`가 `script-src 'self'`에 막혔다는 오류가 화면마다 하나씩 찍혔다. 기능은 정상이었다.
- 원인: Cloudflare는 무료 요금제에서 방문 통계(Web Analytics)를 자동으로 켜고, 프록시를 거치는 HTML 응답에 통계용 스크립트를 끼워 넣는다. 저장소의 HTML에는 이 스크립트가 없다. 브라우저의 요청에만 넣어서, `curl`로 받은 HTML에도 없었다(`User-Agent`와 `Accept`를 브라우저처럼 보내야 보인다).
- 해결: Cloudflare 대시보드에서 껐다(Web Analytics → Manage site → Disable). 방문 통계를 쓰지 않는다. 끈 직후에는 계속 들어왔고 몇 분 안에 멈췄다.
- 고려한 대안: CSP의 `script-src`에 이 스크립트를 허용하는 것. 쓰지 않는 스크립트 때문에 허용 목록을 넓히지 않았다. 편집 토큰이 브라우저에 있어서 바깥 스크립트는 하나도 두지 않는다(아래 "보안 헤더").
- CSP는 의도대로 동작했다. 우리가 넣지 않은 스크립트가 중간에서 끼어들었고, 실행되지 않았다.
- 로컬과 테스트에는 CDN이 없어서 운영에서만 드러났다. 배포한 뒤 운영 화면을 브라우저로 열어 콘솔을 보다가 찾았다.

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
- MinIO는 `@ServiceConnection`이 지원하지 않아서, 컨테이너 주소를 `app.storage.*` 프로퍼티로 넣어 주는 빈(`DynamicPropertyRegistrar`)을 같은 파일에 둔다. 앱은 운영과 같은 S3 클라이언트 코드로 MinIO에 붙는다.
- Gotenberg의 접속 설정(프로퍼티 이름, 클라이언트 빈)은 아직 만들지 않았다. 쓰는 기능(#14 PDF)에서 정한다.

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

### 이미지 업로드: 파일은 API 서버를 거치지 않는다 (#8)
- 흐름: `POST /api/deck/images/uploads`(`{contentType, size}`) → 201 `{id, uploadUrl, expiresAt}` → 브라우저가 `uploadUrl`에 `PUT`(같은 `Content-Type`) → `POST /api/deck/images/{id}/complete` → 202 → `GET /api/deck/images/{id}`로 READY나 FAILED가 될 때까지 조회.
- 왜: 20MB 파일을 앱이 받아서 다시 저장소로 보내면 업로드 하나가 요청 스레드와 메모리를 몇 초씩 잡는다. 서명된 주소(presigned URL)를 내주면 앱은 짧은 요청 두 개만 처리한다.
- 주소 하나가 허락하는 것은 좁다([ImageStorage](src/main/java/com/simplyslides/image/ImageStorage.java)): 이 덱 이미지 자리(`uploads/{id}`) 하나에, 요청한 형식과 정확히 그 크기로, 5분 안에 `PUT`. `Content-Type`과 `Content-Length`가 서명에 들어 있어서 다른 형식이나 다른 크기로 보내면 저장소가 403으로 거절한다. 20MB 상한을 저장소가 지킨다.
- 완료 알림을 따로 받는 이유: 저장소는 업로드가 끝난 것을 앱에 알려 주지 않는다. 앱은 알림을 받으면 파일이 정말 있는지 저장소에 확인(HEAD)하고, 없으면 409 `UPLOAD_NOT_FOUND`다.
- 요청할 때 받은 형식은 믿지 않는다. 처리할 때 파일 앞부분(매직 바이트)으로 다시 본다. GIF와 SVG는 발급 단계에서 415다.
- 감수한 것
  - 화면이 요청을 세 번 보내야 하고, 주소만 받고 올리지 않은 UPLOADING 행이 남는다. 덱당 300장 상한은 이 행들도 센다. 남은 행은 예약 작업이 시간을 기준으로 지운다(아래 "덱 이미지 정리").
  - 덱당 이미지 수는 세고 나서 넣는다. 동시에 여러 요청이 오면 상한을 몇 장 넘을 수 있다. 요청 횟수 제한(#13)이 그 폭을 묶는다.

### 이미지 저장소: 버킷 둘 (#8)
- 비공개 버킷: `uploads/{덱 이미지 ID}`(방금 올라온 파일, 처리 뒤 지운다)와 `originals/{내용 해시}`(보관하는 원본). 공개 버킷: `{내용 해시}/{가로}.webp`.
- 왜 버킷을 나눴나: R2의 공개 설정은 버킷 단위다. 접두어로만 나누면 원본까지 공개된다. 원본에는 위치 정보(EXIF) 같은 것이 그대로 들어 있어서 밖에 내놓지 않는다. 크기별 WebP는 새로 인코딩한 파일이라 그런 정보가 없다.
- 공개 파일의 이름에 내용 해시가 들어 있고, 올릴 때 `Cache-Control: public, max-age=31536000, immutable`을 함께 저장한다. 내용이 바뀌면 이름이 바뀌므로 브라우저와 CDN이 영원히 캐시해도 된다.
- 접속 정보는 환경 변수로만 받는다(`STORAGE_*`, `IMAGE_PUBLIC_BASE_URL`). 코드는 S3 API만 쓰므로 로컬·테스트의 MinIO와 운영의 R2가 같은 코드로 돈다. 서명된 주소를 만들 때 쓰는 주소(`STORAGE_PRESIGN_ENDPOINT`)만 따로 둘 수 있다. 로컬에서 앱은 `minio:9000`으로 붙지만 브라우저는 `localhost:9000`으로 올려야 하기 때문이다.
- 원본을 보관할 때는 `uploads/{id}`를 `originals/{해시}`로 저장소 안에서 복사한다(앱이 다시 올리지 않는다). 복사 조건에 내려받을 때의 ETag를 걸어서, 해시를 계산한 뒤 누가 같은 자리에 다른 파일을 올렸으면 복사가 실패한다.

### 이미지 처리: 상한 안에서만 돈다 (#9)
- 완료 알림은 덱 이미지를 PROCESSING으로 바꾸고 대기열에 넣은 뒤 바로 202를 돌려준다. 처리는 요청과 별개의 스레드에서 돈다([ImageProcessingQueue](src/main/java/com/simplyslides/image/ImageProcessingQueue.java), [ImageProcessor](src/main/java/com/simplyslides/image/ImageProcessor.java)).
- 대기열: JDK `ThreadPoolExecutor`(스레드 2, `ArrayBlockingQueue` 50). 값은 [application.properties](src/main/resources/application.properties)의 `app.image.processing.*`에 있다.
  - 왜 메시지 큐(Redis, Kafka)가 아닌가: 서버가 한 대이고 처리가 몇 초다. 프로세스 안의 대기열이면 설치하고 지켜볼 것이 늘지 않는다.
  - 감수한 것: 대기열이 메모리에 있어서 서버가 내려가면 기다리던 일이 사라진다(아래 "다시 시작"). 서버를 늘리면 동시 실행 2가 서버마다 따로 적용된다.
- 가득 차면: 받지 않는다. 상태를 UPLOADING으로 되돌리고 503 `QUEUE_FULL`과 `Retry-After: 5`를 돌려준다. 올린 파일은 그대로라서 화면은 같은 완료 알림만 다시 보내면 된다.
  - 대안은 DB에 PROCESSING으로 쌓아 두고 나중에 꺼내는 것이다. 요청은 실패하지 않지만 대기 시간에 상한이 없어지고, 쌓인 행을 꺼내는 작업이 따로 필요하다.
- 완료 알림을 여러 번 보내도 한 번만 처리한다. `UPDATE ... WHERE status = 'UPLOADING'`이 1행을 바꾼 요청만 대기열에 넣는다. 이미 넘어간 이미지에 온 알림은 지금 상태를 돌려준다.
- 시간 상한 30초: 처리 스레드는 실제 작업을 다른 스레드에 맡기고 `Future.get(30초)`로 기다린다. 넘으면 `cancel(true)`로 인터럽트하고 FAILED(`PROCESSING_TIMEOUT`)로 바꾼다. 인터럽트되면 cwebp 프로세스가 끝나고 저장소 호출이 끊긴다.
  - 감수한 것: 자바 코드로 도는 디코딩은 인터럽트로 멈추지 않는다. 그 스레드는 디코딩을 마친 뒤에야 끝나므로 잠깐 세 장이 함께 돌 수 있다. 픽셀 수 상한과 디코딩 예산이 그 시간을 몇 초로 묶는다. 늦게 끝난 작업이 상태를 바꾸려 해도 `WHERE status = 'PROCESSING'` 조건 때문에 FAILED는 그대로다.
- 트랜잭션: 처리 전체를 트랜잭션으로 묶지 않는다. 내려받기·디코딩·올리기가 도는 몇 초 동안 DB 커넥션을 잡지 않으려고, 짧은 문장을 하나씩 보낸다. 대신 순서로 정합성을 지킨다: 저장소에 파일을 다 올린 뒤 파일 행을 넣고, 마지막에 READY로 바꾼다. 중간에 죽으면 저장소에 주인 없는 파일만 남고, READY인 이미지는 항상 파일이 있다.
- 다시 시작: 서버가 시작할 때 PROCESSING으로 남은 덱 이미지를 모두 FAILED(`PROCESSING_TIMEOUT`)로 바꾼다. 사용자는 실패를 보고 다시 올린다.
  - 대안은 남은 것을 다시 대기열에 넣는 것이다. 그러려면 올린 파일을 처리 뒤에도 남겨야 하고, 서버를 죽인 바로 그 파일을 다시 처리해 또 죽는 경우를 막아야 한다. 배포 때 몇 장이 실패하는 쪽을 골랐다.
  - 서버가 두 대 이상이면 이 문장은 다른 서버가 처리 중인 것까지 실패로 바꾼다. 그때는 처리 시작 시각 기준으로 바꿔야 한다.
- 파일 탓이 아닌 실패(저장소 장애 등)는 이유 없이 FAILED로 두고 원인은 로그에 남긴다.

### 이미지 처리: 디코딩 전에 거르고, 디코딩 메모리에 예산을 둔다 (#9)
- 압축된 이미지는 파일 크기로 메모리 사용량을 알 수 없다. 1MB짜리 PNG가 풀면 4억 픽셀일 수 있다(압축 폭탄).
- 픽셀 수 상한: 디코딩하기 전에 파일 헤더에서 가로세로만 읽어([ImageHeader](src/main/java/com/simplyslides/image/ImageHeader.java)) 5,000만 픽셀을 넘으면 FAILED(`PIXEL_LIMIT_EXCEEDED`)다. 20000x20000 PNG를 검사하는 동안 힙을 10MB 넘게 쓰지 않는 것을 테스트가 확인한다.
- 디코딩 예산: 상한 안의 이미지도 통째로 풀면 크다(48MP JPEG 한 장이 144MB). 한 장을 풀 때 쓰는 메모리를 64MB로 묶는다([ImageConverter](src/main/java/com/simplyslides/image/ImageConverter.java), `app.image.decode-budget`).
  - 예산을 넘는 JPEG·PNG는 가로세로 n칸마다 한 픽셀만 읽는다. 디코더가 한 줄씩 풀면서 건너뛰므로 원본 전체가 메모리에 올라오지 않는다. 가장 큰 결과물이 가로 1920이라서 48MP를 절반 크기(12MP)로 읽어도 남는다.
  - 64MB인 이유: 동시 2장이면 128MB로 힙(512MB)의 1/4이다. 화면이 줄여서 올린 파일(긴 변 2048px, 약 400만 픽셀)은 예산에 걸리지 않아 그대로 읽는다.
  - WebP는 scrimage가 외부 프로세스(dwebp)로 통째로 풀어서 건너뛰며 읽을 수 없다. 예산을 넘는 WebP(약 560만 픽셀 초과)는 풀지 않고 `PIXEL_LIMIT_EXCEEDED`로 거부한다. JPEG·PNG보다 상한이 낮다.
- 감수한 것
  - 예산을 넘는 원본은 줄여 읽은 픽셀로 결과를 만든다. 건너뛰며 읽기는 평균을 내지 않아서, 줄이는 비율이 큰 이미지는 가는 선이 거칠어질 수 있다.
  - 세로로 아주 긴 이미지처럼 줄여 읽은 가로가 1920보다 작아지면 그 크기는 조금 늘려서 만든다.
  - 저장하는 가로세로는 헤더의 원본 값이다. 회전 정보(EXIF)는 직접 읽어 반영한다.
- WebP 품질은 80이다. 임시 값이다. cwebp의 기본값(75)보다 한 단계 높게 잡았고, [성능 측정 계획](docs/perf-plan.md) 1번(표본 40장의 SSIM)으로 정한다.

### 중복 처리: 잠그지 않고 유니크 키로 정리한다 (#10)
- 내려받은 파일의 SHA-256으로 `image_file`을 먼저 찾는다. 있으면 변환도 저장도 하지 않고 그 파일을 덱 이미지에 잇는다.
- 같은 파일이 동시에 처음 처리되면 둘 다 변환한다. 저장소에는 같은 이름에 같은 내용이 덮이고, 파일 행은 `UNIQUE(content_hash)` 때문에 한쪽만 들어간다. 진 쪽은 예외를 받아 이긴 쪽의 행을 읽어서 쓴다.
  - 대안은 해시별 잠금(Redis나 `SELECT ... FOR UPDATE`)으로 한쪽을 기다리게 하는 것이다. 변환은 한 번으로 줄지만, 몇 초짜리 잠금의 만료와 해제를 관리해야 하고 DB 잠금이면 변환 내내 커넥션을 잡는다. 같은 사진이 같은 순간에 처음 올라오는 일은 드물어서 변환 한 번을 더 쓰는 쪽을 골랐다.
- 같은 덱에 같은 사진을 다시 올리면 READY로 바꾸는 문장이 `UNIQUE(deck_id, image_file_id)`에 걸린다. 새 덱 이미지 행을 지우고 먼저 있던 행을 쓴다. 화면은 새 ID로 상태를 묻고 있으므로 "새 ID → 먼저 있던 ID"를 Redis에 1시간 기억해 두고([MergedImages](src/main/java/com/simplyslides/image/MergedImages.java)), 새 ID로 조회하면 먼저 있던 이미지를 돌려준다. 응답의 `id`가 요청한 ID와 다르고, 화면은 응답의 `id`를 슬라이드에 쓴다.
  - Redis인 이유: 화면이 결과를 기다리는 동안만 필요한 값이다. 컬럼을 늘리면 지워야 할 행이 영원히 남는다.
  - 감수한 것: Redis에서 값이 사라지면(재시작, 1시간 경과) 새 ID 조회는 404다. 화면은 실패로 보여 주고, 사진은 이미 목록에 있다.
- 확인: [ImageDedupeTests](src/test/java/com/simplyslides/image/ImageDedupeTests.java). 동시 처리 테스트는 두 처리가 모두 변환에 들어온 뒤에야 진행시켜서, 파일 행 삽입이 반드시 한 번 충돌하게 한다.

### 이미지 삭제: 덱을 바꾸는 요청으로 다룬다 (#47)
- `DELETE /api/deck/images/{imageId}`는 `If-Match`(덱 버전)를 받고, 트랜잭션 하나에서 이 순서로 한다([ImageService.delete](src/main/java/com/simplyslides/image/ImageService.java)).
  1. 덱 버전 올리기(덱 행 잠금). 버전이 다르면 412
  2. 이 덱의 이미지인지 확인. 아니면 404
  3. 슬라이드가 쓰는지 확인. 쓰면 409 `IMAGE_IN_USE`
  4. 처리 중이 아닐 때만 삭제. 0행이면 409 `IMAGES_PROCESSING`
- 왜 쓰이는 이미지를 지우지 않나: 슬라이드 내용(JSON)이 덱 이미지 ID를 가리키고 FK가 없다. 그대로 지우면 없는 이미지를 가리키는 슬라이드가 남고, 사진이 필수인 레이아웃(사진 꽉, 사진+글)의 규칙이 깨진다. 슬라이드를 함께 고쳐 주는 방법은 "한 요청이 조용히 여러 장을 바꾼다"가 되어 하지 않았다. 사용자가 그 장에서 사진을 빼거나 바꾼 뒤에 지운다.
- 왜 `If-Match`와 덱 버전인가
  - 문제: "쓰이는지 검사 → 삭제" 사이에, 그 이미지를 넣는 슬라이드 저장이 끼어들 수 있다. 검사할 때는 쓰는 장이 없었는데 커밋하고 보면 슬라이드가 없는 이미지를 가리킨다.
  - 슬라이드 저장은 이미 "덱 버전 UPDATE → 이미지가 이 덱의 것인지 검사 → 저장" 순서다. 삭제도 같은 UPDATE를 첫 문장으로 실행하면 두 요청이 덱 행에서 줄을 선다. 먼저 커밋한 쪽만 성공하고, 늦은 쪽은 버전이 달라져 검사에 들어가기도 전에 412로 끝난다. 잠금을 새로 만들지 않고 있던 줄에 세운 것이다.
  - 다른 탭이 예전 이미지 목록을 들고 지워진 사진을 넣으려 할 때도 412로 다시 읽게 된다. 버전을 올리지 않으면 그 저장은 400 `INVALID_IMAGE_REFERENCE`를 받는데, 화면이 스스로 고칠 수 없는 에러다.
  - 공유 조회의 ETag(`"{덱 버전}-{이미지의 마지막 상태 변경 시각}"`)가 예전 값으로 되돌아가지 않는다. 행을 지우면 `MAX(status_changed_at)`이 과거 값으로 돌아갈 수 있는데, 버전이 함께 오르므로 한 번 내보낸 ETag와 같아지지 않는다.
    - 따져 보면 버전을 올리지 않아도 "내용이 다른데 304"는 생기지 않는다. 공유 응답에는 슬라이드가 쓰는 이미지만 들어가고, 쓰이는 이미지는 지울 수 없기 때문이다. 그 추론에 기대지 않고 "ETag는 되돌아가지 않는다"를 지키는 쪽을 골랐다.
  - 대안: 덱 행을 `SELECT ... FOR UPDATE`로 잠그고 버전은 그대로 둔다. `If-Match`가 필요 없고 412도 없다. 대신 잠그는 방법이 둘이 되고(버전 UPDATE, FOR UPDATE), 위의 다른 탭과 ETag 문제를 따로 풀어야 한다.
- 거절(404, 409)되면 예외로 트랜잭션이 통째로 취소되어 덱 버전도 오르지 않는다. 화면은 같은 `If-Match`로 다음 수정을 이어 간다.
- "슬라이드가 쓰는지"는 덱의 슬라이드를 쿼리 한 번으로 읽어 내용의 이미지 칸을 본다(공유 조회가 쓰는 `imageSlots()`와 같다). JSON 안을 SQL로 검색하지 않는다. 이미지 칸의 위치가 레이아웃마다 달라(구성원은 목록 안) 조건이 레이아웃 수만큼 늘고 인덱스도 타지 않는다. 슬라이드는 덱당 100장까지라 읽는 양이 묶여 있다.
- 처리 중인 이미지는 `DELETE ... WHERE status <> 'PROCESSING'` 한 문장으로 거른다. "상태 확인 → 삭제"로 나누면 그 사이에 완료 알림이 와서 처리가 시작될 수 있다. 처리 스레드는 PROCESSING인 행만 바꾸므로, 지운 행을 처리 결과가 되살리지도 않는다.
  - 에러 코드는 새로 만들지 않고 409 `IMAGES_PROCESSING`을 함께 쓴다(PDF 요청이 쓰려고 정해 둔 코드). 화면이 할 일이 같다: 처리가 끝난 뒤 다시 한다.
- 지우는 것은 덱 이미지 행뿐이다. `image_file` 행과 저장소의 파일(원본, 크기별 WebP)은 남긴다. 같은 파일을 다른 덱이 쓸 수 있고(#10), "아무도 쓰지 않는가"를 삭제 요청 안에서 확인하고 지우면 그 사이에 같은 사진을 올린 덱의 파일이 사라질 수 있다.
  - 올리다 만 이미지(UPLOADING)를 지울 때도 `uploads/` 임시 파일은 건드리지 않는다. 수명 주기 규칙이 1일 뒤 치운다. 지운 뒤에 완료 알림이 오면 행이 없어 404다.
- 감수한 것
  - 지운 사진의 파일이 저장소에 남는다. 공개 버킷의 주소는 내용 해시라 추측할 수 없지만, 주소를 이미 아는 사람은 계속 볼 수 있다. 어느 덱도 쓰지 않는 파일의 정리는 따로 한다(#21).
  - 쓰지 않는 사진을 지워도 덱 버전이 오른다. 공유 화면의 내용은 그대로인데 ETag가 바뀌어 다음 공유 조회는 304가 아니라 200이다.
  - 다른 탭에서 덱이 수정된 뒤면 삭제가 412다. 화면은 다시 읽고 알린다(슬라이드 수정과 같은 처리).
- 확인: [ImageDeleteTests](src/test/java/com/simplyslides/image/ImageDeleteTests.java). 같은 덱 버전으로 "삭제"와 "그 이미지를 넣는 슬라이드 저장"을 동시에 보내기를 20번 되풀이해, 매번 하나만 성공하고 다른 쪽은 412이며 슬라이드가 저장됐으면 이미지가 남아 있는지 본다. 삭제에서 덱 버전 UPDATE를 빼면 이 테스트가 실패하는 것도 확인했다(둘 다 성공한다).

### 덱 이미지 정리: 버전은 올리지 않고 줄만 선다 (#50)
- 실패한 덱 이미지(FAILED)와 올리다 만 덱 이미지(UPLOADING)는 화면에 보이지 않는데 덱당 300장 상한을 차지한다. 화면이 지우는 것은 패널을 닫을 때의 실패한 이미지뿐이라(#47), 화면을 그냥 떠나면 남는다. 예약 작업([ImageCleanupJob](src/main/java/com/simplyslides/image/ImageCleanupJob.java))이 10분마다 시간을 기준으로 지운다.
- 정리는 덱 버전을 올리지 않는다. 사용자의 삭제(#47)는 올리는데 여기서는 반대로 골랐다.
  - 왜: 사용자가 시킨 일이 아니다. 버전을 올리면 그 덱을 편집 중인 사용자의 다음 저장이 412로 실패하고, 화면은 덱을 다시 읽으면서 방금 한 수정을 버린다. 이미지 처리가 끝나도 버전을 올리지 않는 것과 같은 이유다.
  - 그래도 덱 행은 잠근다(`SELECT ... FOR UPDATE`, [DeckVersionUpdater.lock](src/main/java/com/simplyslides/deck/DeckVersionUpdater.java)). 슬라이드 저장은 이미지가 이 덱의 것인지만 보므로 FAILED인 이미지도 슬라이드에 넣을 수 있다. 잠그지 않으면 "쓰이는지 검사 → 삭제" 사이에 그 저장이 끼어든다. 슬라이드 저장의 덱 버전 UPDATE가 같은 행을 잠그므로 둘은 줄을 선다. 저장이 먼저면 정리가 그 이미지를 건너뛰고, 정리가 먼저면 저장이 400 `INVALID_IMAGE_REFERENCE`로 거절된다.
  - 순서가 이 결과를 만든다. 두 쪽 모두 트랜잭션의 첫 문장이 잠금이고 읽기는 그 뒤다. MySQL(REPEATABLE READ)은 트랜잭션의 첫 읽기 시점의 데이터를 보므로, 줄에서 기다린 쪽은 앞 트랜잭션이 커밋한 결과를 읽는다.
    - 그래서 잠금 앞에 읽기를 하나라도 넣으면 깨진다. 기다리기 전에 만든 스냅샷으로 이미지를 검사해 지워진 이미지를 "있다"고 본다. 이 규칙은 [DeckVersionUpdater](src/main/java/com/simplyslides/deck/DeckVersionUpdater.java) 주석에 적었고, 덱을 바꾸는 요청은 모두 이것을 트랜잭션의 첫 문장으로 부른다.
  - #47에서 버전을 올린 이유 둘은 여기서 이렇게 된다.
    - "다른 탭이 지워진 사진을 넣으면 412로 다시 읽게 한다": FAILED·UPLOADING 이미지는 패널에 나오지 않아서 화면이 슬라이드에 넣을 길이 없다.
    - "공유 조회의 ETag가 예전 값으로 돌아가지 않는다": 여기서는 돌아갈 수 있다. 행이 사라지면 `MAX(status_changed_at)`이 과거 값이 된다. 그래도 내용이 다른데 304가 되지는 않는다. 덱 버전이 같으니 슬라이드가 같고, 공유 응답의 이미지는 슬라이드가 쓰는 것뿐인데 정리는 그것을 지우지 않으며, 남은 이미지 중 그 시각 뒤에 바뀐 것은 없다(있으면 `MAX`가 그 시각이 아니다). #47에서는 이 추론에 기대지 않는 쪽을 골랐고, 여기서는 편집 중인 사용자의 저장을 깨지 않는 쪽이 더 중요해서 기댄다.
- 시간([application.properties](src/main/resources/application.properties) `app.image.cleanup.*`)
  - FAILED는 1시간 뒤. 화면은 실패 이유를 처리 직후에 읽고(결과 조회는 2분 뒤 그만둔다) 그 뒤로는 이 행을 보지 않는다. 실패 이유는 처리할 때 로그에도 남는다.
  - UPLOADING은 업로드 URL의 유효 시간(5분)이 지나고 10분 뒤. 유효 시간이 끝나기 직전에 시작한 업로드는 그 뒤에 끝나고, 완료 알림은 대기열이 차면 30초쯤 다시 보낸다. 일찍 지우면 올린 사진이 404로 버려지고, 늦게 지우면 상한의 자리 하나를 몇 분 더 차지할 뿐이라 여유를 넉넉히 뒀다.
  - 기준 시각은 만든 시각이 아니라 상태가 바뀐 시각이다. 대기열이 차서 UPLOADING으로 돌아온 이미지는 시각이 새로 찍혀서, 다시 보낼 완료 알림을 기다려 준다.
- 후보 읽기: `INDEX(status, status_changed_at)`를 더했다(V3). 덱 이미지의 대부분은 READY이고 계속 쌓이는데 정리 대상은 늘 몇 건이다.

  | 덱 이미지 300,050행 중 오래된 FAILED 30건 찾기 | 읽은 행 | 정렬 | 걸린 시간 |
  |---|---|---|---|
  | 인덱스 없음 | 300,050 (테이블 전체) | filesort | 92ms |
  | 인덱스 있음 | 30 (범위 조회) | 없음(인덱스 순서) | 0.05ms |

  - 측정: MySQL 8.4(맥 arm64 Docker), 덱 1,000개에 READY 300장씩과 FAILED 35건·UPLOADING 15건을 넣고 `EXPLAIN ANALYZE`를 한 번씩 돌린 값이다. 인덱스 크기는 9.5MB 늘었다(23.6MB → 33.1MB).
  - 92ms를 10분에 한 번 쓰는 것이 급한 문제는 아니다. 고른 이유는 방향이다. 인덱스가 없으면 정리 비용이 "지울 것"이 아니라 "쌓인 것"에 비례해서, 지울 것이 없어도 가장 큰 테이블을 통째로 읽는다. 대가는 상태가 바뀔 때마다(이미지 한 장에 두세 번) 인덱스 하나를 더 고치는 것이다.
  - 다음 묶음은 "몇 번째부터"(OFFSET)가 아니라 마지막으로 읽은 행 다음부터 읽는다(`status_changed_at`, `id`). 슬라이드가 쓰고 있어 지우지 못한 행은 계속 후보로 남는데, 매번 앞에서 500건만 보면 그런 행 뒤의 것에 닿지 못한다.
- 삭제: 후보는 트랜잭션 없이 읽고, 덱 하나씩 짧은 트랜잭션으로 지운다([ImageService.removeStale](src/main/java/com/simplyslides/image/ImageService.java)). 덱 행 잠금을 쥐는 시간이 덱 하나의 슬라이드(100장까지)를 읽고 지우는 동안뿐이다.
  - `DELETE` 문장에 "이 상태가 된 지 오래됐다"는 조건을 다시 담는다. 후보를 읽은 뒤에 완료 알림이 와서 PROCESSING이 된 이미지는 지워지지 않는다(사용자 삭제의 `status <> 'PROCESSING'`과 같은 방법이다).
  - 지우는 것은 덱 이미지 행뿐이다. 저장소를 부르지 않는다. 올리다 만 임시 파일(`uploads/`)은 버킷의 수명 주기 규칙이 1일 뒤 지운다. 그래서 이 작업에는 기다리는 바깥 호출이 없다.
- 예약: `@Scheduled(fixedDelay)`라서 앞 실행이 끝난 뒤부터 10분을 센다(겹쳐 돌지 않는다). 예약 스레드 하나에서 돌고 요청 스레드나 이미지 처리 스레드를 쓰지 않는다. 서버가 한 대라 분산 잠금은 두지 않았다. 여러 대가 되어 겹쳐 돌아도 지우는 조건이 `DELETE` 문장에 있어 결과는 같다.
  - 운영에서 도는지는 관리 포트의 `/actuator/scheduledtasks`로 본다(`docker compose exec app curl -s localhost:8081/actuator/scheduledtasks`). 작업마다 간격, 마지막 실행 시각과 결과(SUCCESS/ERROR, 예외)가 나온다. 로그는 지운 것이 있을 때만 남아서, 로그만으로는 "돌았는데 지울 게 없었다"와 "돌지 않는다"를 구분할 수 없다. 덱 하나의 실패는 작업 안에서 잡으므로 여기서는 성공으로 보이고, 그쪽은 warn 로그로 본다.
  - 테스트 설정은 예약을 끈다(`app.scheduling.enabled=false`). 예약이 테스트 도중에 끼어들면 결과가 타이밍에 따라 달라진다. 대신 "직접 부르면 통과하는데 운영에서는 한 번도 돌지 않는" 실수를 막으려고, 예약을 켜고 간격을 0.2초로 줄여 아무도 부르지 않아도 지워지는지 보는 테스트를 따로 뒀다([ImageCleanupScheduleTests](src/test/java/com/simplyslides/image/ImageCleanupScheduleTests.java)).
- 감수한 것
  - 정리가 도는 동안 그 덱의 저장은 덱 행 잠금을 잠깐 기다린다.
  - 슬라이드가 쓰는 FAILED 이미지는 지워지지 않고 실행 때마다 후보로 읽힌다. 화면은 그런 슬라이드를 만들지 않아 수가 적다고 보았다.
  - 편집 화면이 들고 있던 실패한 이미지가 먼저 정리되면, 패널을 닫을 때 보내는 삭제가 404다. 화면은 조용히 그만둔다(#47의 "한 번 막히면 그만둔다").
  - ETag에 대한 위 추론은 "공유 응답에는 슬라이드가 쓰는 이미지만 들어간다"에 기댄다. 그 규칙을 바꾸면 정리도 함께 봐야 한다.
- 확인: [ImageCleanupTests](src/test/java/com/simplyslides/image/ImageCleanupTests.java). 정리, 슬라이드 저장, 업로드 URL 요청을 같은 덱에 동시에 보내기를 20번 되풀이해 셋 다 성공하고 덱 버전은 저장 한 번만큼만 오르는지 본다. 정리와 "그 이미지를 넣는 슬라이드 저장"을 동시에 보내기도 30번 되풀이해, 슬라이드가 저장됐으면 이미지가 남아 있는지 본다. 덱 행 잠금을 빼면 이 테스트가 실패하는 것도 확인했다(슬라이드는 저장됐는데 이미지가 없다).

### 무료 소재: Pexels에서 Pixabay로 바꿨다 (#12)
- 처음 명세는 Pexels였다. 구현 직전(2026-12)에 Pexels가 새 API 키 발급을 멈췄고 재개 날짜가 없었다. 아직 코드가 없을 때라 명세만 바꿨다.
- 대안을 고른 기준은 "이미 만든 설계를 그대로 쓸 수 있는가"였다.

  | 기준 | Pixabay | Unsplash | Openverse |
  |---|---|---|---|
  | 서버가 내려받아 우리 파이프라인으로 처리 | 오히려 요구한다(핫링크 금지) | 금지. 사진을 Unsplash 주소로 보여 줘야 한다 | 가능 |
  | 내려받을 호스트가 고정(SSRF 걱정 없음) | `pixabay.com`, `cdn.pixabay.com` | 고정 | 원본 사이트마다 다르다 |
  | 검색 결과 캐시 | 24시간 캐시를 요구한다 | 가능 | 가능 |
  | 키 발급과 한도 | 가입하면 받는다. 키 하나에 1분 100회 | 처음 시간당 50회, 늘리려면 심사 | 키 없이도 되지만 한도가 낮다 |
  | 라이선스·출처 | 하나. 작가 표기 선택, "Pixabay에서 왔다"만 표시 | 하나. 작가 표기 필수 | 사진마다 다르다 |

- Pixabay를 골랐다. 서버 프록시, 24시간 캐시, 고정 호스트에서 내려받기, 업로드와 같은 파이프라인이 그대로 남는다. 바뀐 것은 이름, 한도의 단위(시간당 → 분당), 가져오기 요청의 엔드포인트다.
- 감수한 것: 무료 API가 주는 가장 큰 사진이 1280px라 Pixabay 사진에는 1920 WebP가 없다. 넓은 화면의 재생 모드에서만 차이가 보이고, 휴대폰 화면과 PDF(1080)에는 충분하다.
- 배운 것: 외부 서비스는 약관과 키 발급도 장애가 될 수 있다. 그래서 Pixabay 호출은 클래스 하나에만 두고, 저장하는 데이터에는 출처 종류(`PIXABAY`)와 작가 표기만 남긴다. 다시 바꿔야 해도 고칠 곳이 그 둘이다.

### 무료 소재 검색: 남의 서버를 부르는 일에 상한을 둔다 (#12)
- 서버가 대신 부른다(`GET /api/stock-photos`). API 키가 브라우저에 가지 않고, 호출 수를 한 곳에서 줄일 수 있다. Pixabay의 주소·요청 형식·응답의 칸 이름·오류 형식은 클래스 하나([PixabayClient](src/main/java/com/simplyslides/stock/PixabayClient.java))만 안다.
- 걸어 둔 상한

  | 무엇을 | 값 | 왜 |
  |---|---|---|
  | Pixabay 응답을 기다리는 시간 | 3초(연결부터 본문을 다 읽을 때까지) | 요청 스레드가 남의 서버에 묶이는 시간의 상한이다. 넘으면 "지금 검색할 수 없음"으로 답한다 |
  | 같은 검색을 다시 부르지 않는 시간 | 24시간(Redis) | Pixabay 약관이 요구하는 값이고, 호출 수를 줄이는 주된 수단이다("성능 측정 7") |
  | 한 사람의 검색 | IP별 1분 30회 | 한 사람이 키 하나의 한도(1분 100회)를 다 쓰지 못하게 한다 |
  | 한도를 넘긴 뒤 | Pixabay가 알려 준 시간만큼 부르지 않는다(1\~60초) | 넘긴 뒤에도 계속 부르면 넘긴 상태가 이어진다 |
  | 검색어, 페이지 | 1\~100자, 1\~25쪽 | 범위 밖이면 400이고 Pixabay를 부르지 않는다. Pixabay는 검색 하나에 500장까지만 준다(20장 × 25쪽) |

- 검색은 실패하지 않는다. Pixabay가 느리거나 오류를 주거나 한도를 넘겼을 때 200과 `{"available": false, "photos": []}`로 답한다. 남의 장애가 우리 화면의 에러가 되지 않는다. 결과가 0장인 검색(`available: true`)과 구분되므로 화면은 "결과 없음"과 "지금은 검색할 수 없음"을 다르게 보여 줄 수 있다.
  - 대안은 503이었다. 편집 화면에서 소재 검색은 없어도 되는 기능이라, 호출하는 쪽이 에러 처리를 빠뜨려도 화면이 멈추지 않는 쪽을 골랐다.
  - 감수한 것: 상태 코드만 보는 모니터링에는 Pixabay 장애가 보이지 않는다. 경고 로그로 남긴다(이유만 적고 요청 주소는 적지 않는다).
- 캐시([StockCache](src/main/java/com/simplyslides/stock/StockCache.java)): 키는 `stock:search:{페이지}:{정규화한 검색어}`다. 정규화는 공백 정리와 소문자로 바꾸기뿐이라 `" Cat  "`과 `"cat"`이 같은 검색이다.
  - 담는 것은 Pixabay의 응답 원문이 아니라 우리가 내려 주는 목록이다. 원문의 3분의 1쯤이고(사진 20장에 약 27KB → 9\~10KB), 쓰지 않는 칸이 Redis에 들어가지 않는다. 감수한 것: 응답에 칸을 더하면 이미 캐시된 검색에는 24시간 동안 그 칸이 없다.
  - 결과가 0장인 검색과 결과의 끝을 넘은 페이지도 담는다(Pixabay가 "정상적으로 없다"고 답한 것이다). 실패는 담지 않는다. 담으면 Pixabay가 돌아온 뒤에도 24시간 동안 빈 화면이다.
  - 검색에서 받은 사진 20장의 정보(내려받을 주소, 작가)를 `stock:photo:{사진 ID}`에도 넣어 둔다. 검색 결과에서 고른 사진은 Pixabay를 다시 부르지 않고 가져온다. 감수한 것: 새 검색 한 번에 Redis 쓰기가 21번이다.
  - 캐시에 없는 같은 검색이 동시에 여럿 오면 Pixabay는 한 번만 부른다(아래 "같은 검색이 몰리면 Pixabay는 한 번만 부른다"). 처음에는 합치지 않았고, 측정에서 그 비용이 보였다(검색어 50개에 호출 70번).
- Redis에 닿지 못하면 Pixabay를 부르지 않고 "지금 검색할 수 없음"으로 답한다. 요청 횟수 제한은 반대로 통과시킨다. 기준은 "막았을 때 잃는 것"이다. 횟수 제한이 막으면 덱 생성 같은 핵심 기능이 멈추지만, 소재 검색이 멈추면 사진을 직접 올리면 된다. 캐시 없이 Pixabay를 부르면 모든 검색이 호출이 되어 한도와 약관(24시간 캐시)을 함께 어긴다.
- 한도를 넘긴 뒤 쉬기: Pixabay가 429를 주면 `X-RateLimit-Reset`(한도가 다시 열릴 때까지 남은 초)만큼 Redis 키 `stock:paused`를 둔다. 키가 있는 동안에는 캐시에 없는 검색과 사진 조회를 부르지 않고 바로 답한다(캐시에 있는 것은 그대로 답한다). 헤더가 없거나 이상하면 60초로 보고, 길어도 60초를 넘기지 않는다.
  - IP별 제한은 한 사람이 과하게 쓰는 것만 막는다. 여러 사람의 합이 100을 넘는 것은 못 막는다. 서버에서 "1분 100회"를 미리 세는 방법도 있지만 Pixabay의 구간과 어긋나고 서버가 하나 더 틀릴 곳이 된다. 답을 아는 쪽(Pixabay)의 신호를 따르기로 했다.
  - 감수한 것: 넘긴 순간의 요청 한 번은 실패한다. 응답이 4xx·5xx나 시간 초과일 때는 쉬지 않는다(잠깐의 오류로 검색 전체가 닫히지 않게).
- 오류를 글자로 구분한다. Pixabay는 오류를 JSON이 아니라 "HTTP 400 + 글자 한 줄"로 준다. 틀린 키, 없는 사진 ID, 결과의 끝을 넘은 페이지가 모두 400이라 본문의 글자(`does not exist`, `out of valid range`)를 본다. 문서에 없는 형식이라 실제 응답을 테스트 견본으로 저장했고(`src/test/resources/pixabay`), 글자가 바뀌면 "없음"이 "지금 할 수 없음"으로 바뀐다(틀려도 안전한 쪽이다).
- API 키: 쿼리 문자열로 보내야 한다(Pixabay의 방식). 그래서 요청 주소를 로그와 예외 메시지에 남기지 않고, HTTP 클라이언트의 예외 메시지(주소가 들어 있다)도 옮기지 않고 종류만 적는다. 응답·로그·Redis에 키가 없다는 것은 테스트가 본다. 키가 없어도 앱은 뜬다(경고 로그 한 줄, 검색은 `available: false`, 가져오기는 503). 키를 빠뜨린 배포가 덱 편집까지 멈추는 것보다 낫다.
- 검색어는 주소 틀의 변수로 넣는다(`?q={q}`). 통째로 인코딩되어 검색어에 `&`나 `=`가 있어도 다른 파라미터가 되지 않는다.
- 미리보기 주소는 둘을 준다. `thumbnailUrl`은 150px이고 `cdn.pixabay.com`의 고정 주소다. `previewUrl`은 640px이고 문서에 24시간 유효라고 적힌 임시 주소다. 캐시도 24시간이라 캐시 끝 무렵의 응답에서는 640px 주소가 곧 죽을 수 있다. 화면이 작은 것을 먼저 보여 주고 큰 것이 실패하면 작은 것으로 남게 하려고 둘 다 준다. 작가 링크와 사진 페이지 링크는 `https://pixabay.com/`으로 시작할 때만 내려 준다(화면이 링크로 쓰는 값이다).
- 테스트([StockSearchTests](src/test/java/com/simplyslides/stock/StockSearchTests.java)): Pixabay는 JDK의 `HttpServer`로 만든 가짜 서버가 대신하고([FakePixabay](src/test/java/com/simplyslides/support/FakePixabay.java)), 받은 요청을 세어 "부르지 않았다"를 확인한다. 응답 견본은 실제 응답이다. Redis는 실제 컨테이너다. Redis에 닿지 못하는 경우만 Spring 없이 닫힌 포트를 가리키는 연결로 본다([StockCacheDownTests](src/test/java/com/simplyslides/stock/StockCacheDownTests.java)).

### 무료 소재 검색: 같은 검색이 몰리면 Pixabay는 한 번만 부른다 (#18)
- 문제: 캐시가 빈 순간에 같은 검색어가 한꺼번에 오면, 요청마다 "캐시에 없음"을 보고 각자 Pixabay를 부른다(cache stampede). 측정에서 같은 검색어 동시 요청 50개가 Pixabay 호출 50번이 됐다. 한도는 API 키 하나에 1분 100회다.
- 방법([StockPhotoService](src/main/java/com/simplyslides/stock/StockPhotoService.java)): 앱 메모리에 "지금 받아 오는 중인 검색"을 적는 맵(`ConcurrentHashMap`)을 둔다. 키는 캐시와 같은 기준(정규화한 검색어 + 페이지)이고, 값은 곧 채워질 결과(`CompletableFuture`)다. 캐시에 없으면 `putIfAbsent`로 표시를 넣는다. 넣는 데 성공한 요청 하나만 Pixabay를 부르고 결과를 채운다. 나머지 요청은 먼저 들어간 표시를 돌려받아 그 결과가 채워지기를 기다린다. 검색어나 페이지가 다르면 키가 달라서 합치지 않는다.
- 앱 메모리 안에서 합친다. Redis 분산 락을 쓰지 않았다.
  - 왜: 운영 앱이 1대다. 분산 락은 잠금의 만료 시간, 잠금을 쥔 앱이 죽었을 때의 처리, 기다리는 앱에 결과를 전하는 방법까지 정해야 해서 범위가 몇 배가 된다.
  - 감수한 것: 앱을 N대로 늘리면 같은 검색을 최대 N번 부른다. 그래도 호출 수는 요청 수가 아니라 앱 수에 묶인다.
- 실패도 함께 받는다. 먼저 부른 요청이 실패하면(시간 초과, 429, 오류 응답, 429 뒤 쉬는 중) 기다리던 요청도 `available: false`를 받는다.
  - 왜: 기다리던 요청이 각자 다시 부르면, Pixabay가 느리거나 멈췄을 때 몰림이 그대로 남는다. 한도를 넘겨 429를 받은 직후라면 넘긴 상태를 더 늘린다.
  - 감수한 것: 우연한 실패 한 번이 그때 기다리던 요청 모두의 실패가 된다. 실패는 캐시하지 않고 표시도 지우므로, 실패가 끝난 뒤에 온 요청은 다시 부른다.
- 기다리는 시간의 상한: Pixabay 호출 시간 상한 + 1초(운영에서는 4초). 넘으면 `available: false`다.
  - 왜 이 값인가: 먼저 부른 요청이 하는 일은 Pixabay 호출(3초 안에 끝난다)과 캐시 읽기·쓰기다. 1초는 캐시 몫의 여유다(평소에는 몇 ms다). 호출 상한과 같은 3초로 두면, Pixabay가 3초 직전에 답했을 때 먼저 부른 요청은 성공하고 기다리던 요청만 실패할 수 있다.
  - 설정을 따로 두지 않고 `app.stock.timeout`에서 계산한다. 따로 두면 호출 상한보다 짧게 잘못 맞출 수 있고, 맞춰야 할 값이 하나 는다.
  - 이 상한에 걸리는 경우: 먼저 부른 요청이 Pixabay의 답을 받은 뒤 Redis에 쓰다가 막힐 때다(Redis 명령 하나의 상한이 2초이고, 검색 한 번에 쓰기가 21번이다). 감수한 것: 그때 기다리던 요청은 결과가 곧 나오더라도 4초에서 "지금 검색할 수 없음"으로 끝난다.
- 기다리는 요청은 요청 스레드 하나를 쥐고 기다린다(Tomcat은 요청 하나에 스레드 하나를 쓴다). 전보다 나빠지지 않는다. 전에는 그 요청이 직접 Pixabay를 부르며 같은 시간 동안 스레드를 쥐고 있었다. 감수한 것: 같은 검색이 몰린 만큼 스레드가 잠깐 묶이는 것은 그대로다(길어도 4초, Tomcat 스레드는 기본값 200개).
- 순서가 틀리면 또 부르거나 영영 기다리게 되는 곳
  - Pixabay 호출을 `computeIfAbsent`의 람다 안에서 하지 않는다. 람다가 도는 동안 맵이 같은 칸에 든 다른 검색어까지 막는다. `putIfAbsent`는 넣기만 하고 바로 끝난다.
  - 표시를 넣은 직후 캐시를 한 번 더 본다. 처음 캐시를 본 때와 표시를 넣은 때 사이에 앞 요청이 캐시에 쓰고 표시를 지웠을 수 있다.
  - 표시는 캐시에 쓴 뒤에 지운다. 먼저 지우면 그 사이에 온 요청이 캐시에도 표시에도 없어서 또 부른다.
  - 표시는 `finally`에서 지운다(성공, 실패, 예상하지 못한 예외 모두). 남으면 그 검색어의 다음 요청들이 채워지지 않는 결과를 기다린다.
- 범위: 검색만 합쳤다. 가져오기의 사진 조회(`find`)도 같은 모양으로 겹칠 수 있지만 하지 않았다. 검색 결과에서 고른 사진은 검색 때 캐시에 넣어 둔 정보로 가져오므로 Pixabay를 부르지 않는다.
- 테스트([StockSearchCoalescingTests](src/test/java/com/simplyslides/stock/StockSearchCoalescingTests.java)): 요청이 실제로 겹쳐야 의미가 있다. 차례로 처리되면 뒤 요청은 캐시에서 답을 받아서, 합치지 않아도 호출이 1번이다. 그래서 가짜 Pixabay가 0.5초 뒤에 답하게 하고 스레드 10개를 함께 출발시킨다. "가장 늦게 출발한 요청도 가장 먼저 끝난 요청보다 먼저 출발했다"도 함께 확인한다. 합치기 전 코드에서는 같은 테스트가 "1번이어야 하는데 10번"으로 실패한다. 기다리는 시간의 상한은 테스트하지 않았다. 먼저 부른 요청이 그 상한보다 먼저 끝나서, Redis를 호출 도중에 멈춰야만 걸린다.
- 측정: "성능 측정 7"의 "같은 검색의 동시 요청 합치기".

### 무료 소재 가져오기: 내려받기는 처리 작업이 한다 (#12)
- 요청(`POST /api/deck/images/pixabay`)은 사진 ID만 받는다. 내려받을 주소와 작가 정보는 서버가 Pixabay(또는 24시간 캐시)에서 받는다. 요청으로 출처를 꾸며 넣을 수 없고, 서버가 여는 주소는 Pixabay가 준 것뿐이다(클라이언트가 준 주소를 서버가 여는 길이 없다).
- 흐름: 요청 스레드는 장수 확인 → 사진 정보 조회(캐시 또는 Pixabay, 길어야 3초) → 덱 이미지 행(`PROCESSING`) 저장 → 대기열에 넣기까지 하고 202로 끝난다. 내려받기는 이미지 처리 스레드가 한다([ImageService](src/main/java/com/simplyslides/image/ImageService.java)).
  - 내려받은 파일을 사용자가 올린 파일과 같은 자리(비공개 버킷의 `uploads/{덱 이미지 ID}`)에 두고, 그 뒤는 업로드와 같은 코드가 처리한다(형식·픽셀 검사, 해시로 중복 확인, WebP 변환). 가져온 사진만의 처리 코드는 "내려받아 그 자리에 두기"뿐이다.
  - 왜 요청 스레드가 내려받지 않나: 내려받기는 최대 13초(연결 3초 + 받기 10초)다. 요청 스레드에서 하면 느린 이미지 서버가 톰캣 스레드를 붙잡고, 동시에 몇 개가 도는지에 상한이 없다. 처리 대기열에는 이미 동시 실행 2, 대기 50, 작업 30초의 상한이 있다.
  - 감수한 것: 내려받은 파일을 저장소에 올렸다가 처리할 때 다시 읽는다(왕복 한 번 더). 느린 내려받기가 처리 자리 하나를 최대 13초 차지해 그동안 업로드 처리가 밀린다. 파일은 메모리에 받으므로 처리 스레드 하나가 최대 20MB를 쓴다(실제 파일은 1280px JPEG라 수백 KB다).
  - DB 커넥션은 외부 호출을 기다리는 동안 잡지 않는다. 사진 조회와 내려받기는 트랜잭션 밖이고, 덱 조회의 쿼리 수는 그대로다(출처와 작가는 이미 읽던 `deck_image` 행의 칸이다).
- 내려받기의 상한과 검사([PixabayClient](src/main/java/com/simplyslides/stock/PixabayClient.java) `download`)
  - 주소는 `https`이고 호스트가 `pixabay.com`, `cdn.pixabay.com`과 정확히 같을 때만 연다. 끝이 같은지로 보면 `evilpixabay.com`이 통과하고, 앞이 같은지로 보면 `pixabay.com.evil.example`이 통과한다. `user@host` 꼴과 포트를 바꾼 주소도 거부한다.
  - 리다이렉트는 HTTP 클라이언트가 따라가지 않게 하고 직접 따라간다. 옮겨 갈 주소마다 같은 검사를 하고 3번을 넘으면 그만둔다. 처음 주소만 검사하면 허용된 호스트가 내부 주소로 넘겨 보내는 것을 못 막는다.
  - 크기는 받으면서 센다(20MB + 1바이트까지만 읽는다). 서버가 말하는 `Content-Length`는 믿지 않는다.
  - 허용 목록은 설정값이다(`app.stock.download.allowed-origins`). 테스트가 가짜 서버를 가리키게 하려는 것이고, 배포되는 기본값이 두 호스트뿐이라는 것은 테스트가 설정 파일을 읽어 확인한다([StockDownloadRulesTests](src/test/java/com/simplyslides/stock/StockDownloadRulesTests.java)).
- 실패는 두 갈래다.

  | 언제 | 응답 | 덱 이미지 |
  |---|---|---|
  | 없는 사진 ID | 404 `NOT_FOUND` | 생기지 않는다 |
  | 사진 정보를 받지 못함(시간 초과, 오류, 한도 초과, Redis 장애, 키 없음) | 503 `STOCK_UNAVAILABLE` + `Retry-After` | 생기지 않는다 |
  | 처리 대기열이 가득 참 | 503 `QUEUE_FULL` + `Retry-After` | 생기지 않는다(넣었던 행을 지운다) |
  | 내려받기 실패(허용하지 않는 주소, 리다이렉트, 크기, 시간, 이미지 서버 오류) | 202 뒤에 `FAILED` `DOWNLOAD_FAILED` | 실패로 남는다 |

  - 202를 준 뒤의 실패는 모두 `FAILED`로 끝난다. 처리 스레드에서 난 예외가 상태를 남기지 않고 빠져나가면 행이 `PROCESSING`에 남아 화면이 끝없이 기다린다. 내려받기를 처리 작업 안에서 돌려서, 업로드 처리에 이미 있던 "예외와 시간 초과는 FAILED로" 경로를 그대로 탄다. 저장소 장애와 예상하지 못한 예외도 테스트로 확인했다([PixabayImportQueueTests](src/test/java/com/simplyslides/image/PixabayImportQueueTests.java)).
  - `Retry-After`는 Pixabay가 한도가 열릴 시각을 알려 줬으면 그 값, 아니면 10초다.
- 죽은 주소: 큰 사진의 주소(`pixabay.com/get/...`)는 서명이 든 임시 주소인데 문서에 유효 시간이 없다(640px 주소만 24시간이라고 적혀 있다). 캐시(24시간)에 둔 주소가 먼저 죽을 수 있어서, 이미지 서버가 4xx를 주면 그 사진의 캐시를 지운다. 사용자가 다시 가져오면 새 주소를 받는다. 캐시 시간을 줄이는 대안은 얼마로 줄여야 하는지 근거가 없고 호출만 늘어서 고르지 않았다. 감수한 것: 그런 경우 첫 시도는 실패한다.
- 없는 사진 ID는 캐시하지 않는다. 같은 없는 ID를 되풀이해 보내면 매번 Pixabay를 부른다. IP별 1분 30회가 상한이다. 화면은 검색 결과의 ID만 보내므로 정상 사용에서는 생기지 않는다.
- 같은 사진을 여러 덱이 가져오면 사진 조회는 캐시에서 답하지만 파일은 매번 내려받는다(해시를 알아야 중복인지 안다). 변환한 파일과 원본은 해시가 같아 한 벌만 남는다.
- 가져온 사진은 긴 변이 1280px라 1920 WebP가 만들어지지 않는다(늘리지 않는다). 출처(`PIXABAY`)·작가 이름·작가 링크·사진 페이지 링크는 덱 이미지에 저장되어 덱 조회와 공유 조회 응답에 들어간다. 글자는 Pixabay가 준 그대로 저장하고 HTML로 바꾸지 않는다(화면이 텍스트로 넣는다).

#### 손으로 확인한 것 (#12)
로컬 compose(운영과 같은 숫자)에서 실제 Pixabay를 불렀다. 화면은 아직 없어서 API를 직접 불렀다. 호출 수는 Pixabay 응답의 `X-RateLimit-Remaining`으로 셌다(앞뒤로 한 번씩 직접 부르고 그 사이에 줄어든 수에서 직접 부른 1을 뺐다).

| 확인한 것 | 방법 | 결과 |
|---|---|---|
| 한글 검색 | `query=노란 꽃` | 200, `available: true`, 20장. 637ms |
| 영어 검색 | `query=Yellow Flower` | 200, 20장. 354ms |
| 같은 검색 다시 | 앞에서 한 검색 셋을 다시 하고(`"  yellow   FLOWER "`처럼 공백과 대소문자만 다른 것 포함) 검색 결과의 사진 하나를 가져옴 | 검색은 6\~11ms. Pixabay 호출 0번(남은 횟수 98 → 97, 줄어든 1은 세려고 직접 부른 것) |
| 새 검색 | `query=mountain lake` | 350ms. Pixabay 호출 1번(97 → 95, 그중 1은 직접 부른 것) |
| 검색 결과의 사진 가져오기 | 검색 결과 첫 사진의 ID로 `POST` | 202(20ms) → `READY`. Pixabay 조회 0번, 이미지 서버 요청 1번 |
| 검색하지 않은 사진 가져오기 | `photoId: 1` | 202(291ms, 조회 1번 포함) → `READY`, 1280x960 |
| 없는 사진 | `photoId: 999999999999` | 404 `NOT_FOUND`, 덱 이미지 없음 |
| 만들어진 크기 | 가져온 사진(1280x710)의 `variants` | 480, 1080 둘. 1920 없음 |
| 출처와 작가 | 덱 조회, 공유 조회 | 둘 다 `source: PIXABAY`, 작가 이름, `https://pixabay.com/users/...`, 사진 페이지 링크 |
| PDF | 가져온 사진을 사진 꽉 장에 넣고 PDF 요청 | `READY`, 712KB. 사진이 쪽에 들어감 |
| API 키 | 앱 로그와 Redis에 든 값에서 키를 검색 | 0건 |
| 키 없이 띄우기 | `PIXABAY_API_KEY`를 비우고 다시 띄움 | 앱이 뜨고 health `UP`. 새 검색은 200 `available: false`, 캐시에 있는 검색은 그대로 20장, 가져오기는 503 `STOCK_UNAVAILABLE`과 `Retry-After: 10`, 덱 조회는 200 |
| 운영 compose | `docker compose -f compose.yaml -f deploy/compose.prod.yaml config` | 앱 환경 변수에 `PIXABAY_API_KEY`가 넘어감 |

- 이 확인에서 앱이 Pixabay API를 부른 횟수는 6번(검색 4, 사진 조회 2), 이미지 서버 요청은 4번이다.
- 세는 방법에서 걸린 것: 같은 주소로 다시 부르면 Pixabay 앞단의 캐시가 답해서(`cf-cache-status: HIT`) 남은 횟수가 줄지 않고 헤더도 예전 값 그대로 온다. 셀 때마다 다른 주소를 불러야 했다.
- 확인하지 못한 것: 운영 서버(다른 IP)에서 Pixabay까지의 연결, Cloudflare를 거친 검색, 화면이 미리보기를 보여 줄 때의 CSP. 배포한 뒤에 본다.

### PDF 내보내기: 가장 비싼 작업을 격리하고 상한을 둔다 (#14)
- 흐름: `POST /api/deck/pdf`는 작업을 만들고 202와 작업 ID를 바로 돌려준다. 대기열의 스레드가 Gotenberg에 주소 하나를 넘기면, 크롬이 우리 인쇄 화면(`/print#{렌더링 토큰}`)을 열고 `GET /api/print`로 데이터를 받아 화면과 같은 그리기 모듈로 그린다. 만들어진 PDF를 저장소에 올리면 READY다. 화면은 `GET /api/deck/pdf/{jobId}`로 상태를 묻는다([PdfService](src/main/java/com/simplyslides/pdf/PdfService.java), [PdfRenderer](src/main/java/com/simplyslides/pdf/PdfRenderer.java)).
  - 왜 비동기인가: 렌더링은 30장 덱에 1초쯤이고 상한이 60초다. 요청 하나가 그동안 응답을 기다리게 하면 줄 선 시간까지 더해져 브라우저나 프록시가 먼저 끊는다. 작업 ID를 주면 화면이 "만드는 중"을 보여 주고, 끊겨도 같은 ID로 이어서 묻는다.
- 상한([application.properties](src/main/resources/application.properties)의 `app.pdf.*`): 동시에 1개, 기다리는 것 5개, 한 번에 60초. 대기열은 이미지 처리와 같은 JDK `ThreadPoolExecutor`다([PdfQueue](src/main/java/com/simplyslides/pdf/PdfQueue.java)).
  - 왜 동시 1개인가: 크롬의 메모리는 동시에 그리는 수만큼 는다. 30장 덱으로 재면 Gotenberg 최대 메모리가 1개 441MiB, 2개 697MiB, 3개 927MiB(상한 1GiB)였고, 10개가 모두 끝나는 시간은 거의 같았다(아래 "성능 측정 8"). 늘려서 얻는 것이 없고 잃는 것은 여유다.
  - Gotenberg 쪽도 같은 숫자로 묶는다([compose.yaml](compose.yaml)): `CHROMIUM_MAX_CONCURRENCY=1`(기본 6), `API_TIMEOUT=65s`(기본 30초). 앱이 60초에 손을 뗀 렌더링이 Gotenberg 안에서 아직 돌고 있어도 다음 렌더링과 겹치지 않는다.
  - 감수한 것: 앱이 손을 뗀 뒤에도 그 렌더링은 Gotenberg의 상한(65초)까지 돌 수 있고, 다음 작업은 그동안 Gotenberg 안에서 기다리며 자기 60초를 쓴다. 대기열이 메모리에 있어서 서버를 늘리면 "동시 1개"가 서버마다 따로 적용된다.
- 가득 차면 받지 않는다: 503 `QUEUE_FULL`과 `Retry-After: 10`. 이미 만든 작업 행은 FAILED(`QUEUE_FULL`)로 남기고, 다음 요청이 그 행을 다시 줄 세운다.
- 덱 버전마다 PDF 하나: `pdf_export`의 유니크 키 `(deck_id, deck_version)`가 정한다. 행을 넣다가 유니크 키에 걸리면 먼저 들어간 행을 읽어 그 작업 ID를 돌려준다. 동시에 온 두 요청은 잠금 없이 같은 작업을 받는다. READY면 렌더링 없이 다운로드 주소만 새로 만들어 200으로 준다(2ms, 첫 요청은 약 1초).
  - 실패한 작업을 다시 요청하면 행을 지우지 않고 `UPDATE ... WHERE status = 'FAILED'`로 QUEUED로 되돌린다. 1행을 바꾼 요청만 대기열에 넣으므로 동시에 다시 눌러도 한 번만 그린다. 행을 지우고 새로 넣으면 작업 ID가 바뀌어, 화면이 묻고 있던 ID가 404가 된다.
  - 상태는 모두 조건부 UPDATE로 바꾼다(QUEUED → RENDERING → READY, FAILED는 끝나지 않은 행만). 늦게 끝난 스레드가 이미 정해진 상태를 덮어쓰지 못한다.
- 다시 시작: 서버가 시작할 때 QUEUED·RENDERING으로 남은 행을 FAILED(`INTERRUPTED`)로 바꾼다. 대기열이 메모리에 있어서 그 행을 처리할 스레드는 이제 없다. 그대로 두면 같은 버전의 요청이 끝나지 않는 작업을 계속 돌려받는다. 다시 요청하면 같은 행이 다시 줄을 선다.
  - 서버가 두 대 이상이면 다른 서버가 그리는 중인 작업까지 실패로 바꾼다(이미지 처리와 같은 한계).
- 처리 중인 이미지가 있으면 409 `IMAGES_PROCESSING`이다. 그 사진이 빠진 PDF가 그 버전의 PDF로 굳는 것을 막는다.
- 인쇄용 조회의 쿼리는 슬라이드 수와 무관하게 3개다(덱, 슬라이드, 이미지. 10장과 100장 모두 3). 이미지 주소는 1080 크기 하나만 준다.
  - 이것 때문에 편집 토큰 필터를 편집 API(`/api/deck` 아래)에서만 돌게 좁혔다. 그전에는 `Authorization: Bearer`가 있으면 어느 경로에서든 그 값으로 덱을 찾아서, 렌더링 토큰을 들고 온 인쇄용 조회에 쓸모없는 쿼리가 하나 더 나갔다.
- 테스트: 완료 조건 문장마다 하나씩 [PdfApiTests](src/test/java/com/simplyslides/pdf/PdfApiTests.java)에 있다. 여기서는 Gotenberg 호출을 가짜 크롬으로 바꿔 순서와 시간을 테스트가 정한다(60초를 기다리지 않는다. 시간 초과는 답이 늦은 가짜 서버와 1초 상한으로 확인한다). 진짜 크롬으로만 알 수 있는 것은 [PdfRenderTests](src/test/java/com/simplyslides/pdf/PdfRenderTests.java)가 본다: 만든 PDF를 PDFBox로 열어 쪽 수, 첫 쪽의 제목 글자, 960x540pt(16:9), Pretendard, 1080 사진을 확인한다. PDFBox는 테스트에서만 쓴다.

### PDF: 렌더링 토큰은 "어느 작업의 어느 덱 버전"인지에 묶는다 (#14)
- 크롬은 편집 토큰을 모른다. 대신 2분짜리 1회용 렌더링 토큰을 받는다. 토큰은 주소의 `#` 뒤에 있어서 서버로 가지 않고 어떤 접근 로그에도 남지 않는다. 인쇄 화면이 읽어 `Authorization` 헤더로 보낸다. Gotenberg에 넘기는 주소는 앱 로그에 찍지 않는다.
- 저장: Redis에 키 `pdf:render:{토큰의 SHA-256}`, 값 `작업 ID:덱 ID:덱 버전`, 만료 2분([RenderTokens](src/main/java/com/simplyslides/pdf/RenderTokens.java)). 편집·공유 토큰처럼 원문은 저장하지 않는다.
- 발급 시점은 요청을 받을 때가 아니라 렌더링을 시작할 때다. 요청 때 만들면 줄에서 기다리는 시간(최대 5개 x 60초)이 만료 시간을 깎아서, 차례가 왔을 때 이미 죽은 토큰일 수 있다.
- 1회용: `GETDEL` 한 명령으로 읽으면서 지운다. `GET` 다음에 `DEL`을 따로 보내면 그 사이에 온 두 번째 요청도 읽을 수 있다.
- 덱 버전: 인쇄용 조회는 토큰에 적힌 버전과 지금 덱 버전이 같을 때만 데이터를 준다. 다르면 412이고 작업은 FAILED(`DECK_CHANGED`)가 된다.
  - 없으면 생기는 일: 줄에서 기다리는 사이에 덱이 고쳐지면 "버전 3의 PDF" 행에 버전 4의 내용이 저장된다. 버전 3으로 요청한 사람도, 나중에 버전 3 캐시를 받는 사람도 다른 내용을 받는다.
  - 버전 확인과 슬라이드 읽기는 읽기 전용 트랜잭션 하나에서 한다. MySQL의 기본 격리 수준(REPEATABLE READ)에서는 첫 조회 시점의 모습을 끝까지 보므로, 두 쿼리 사이에 수정이 끼어들어도 버전과 내용이 어긋나지 않는다.
  - 작업을 꺼낼 때도 한 번 비교해서, 이미 달라졌으면 크롬을 띄우지 않고 실패로 끝낸다. 화면은 이 이유를 받으면 "다시 만들기"를 권한다.
- 감수한 것: Redis가 내려가 있으면 PDF를 만들 수 없다(토큰을 만들지 못해 FAILED).

### PDF: 빈 PDF를 READY로 저장하지 않는다 (#14)
- 문제: 크롬은 화면이 데이터를 받지 못해도 "빈 화면의 PDF"를 200으로 돌려준다. 틀린 토큰으로 인쇄 화면을 열어 실제로 빈 한 쪽짜리 PDF가 나오는 것을 먼저 확인했다. 그대로 저장하면 그 버전의 PDF는 계속 빈 파일이다.
- 세 군데에서 막는다.
  1. 인쇄 화면([print.js](src/main/resources/static/js/print.js))은 글꼴과 모든 이미지를 받은 뒤에 준비 신호(`window.printStatus`)를 주고, 실패하면 예외를 던진다. Gotenberg는 이 신호를 기다렸다가 인쇄한다(`waitForExpression`).
  2. Gotenberg 요청에 실패 조건 셋을 건다([GotenbergClient](src/main/java/com/simplyslides/pdf/GotenbergClient.java)): 리소스가 4xx·5xx로 답함, 리소스를 받지 못함, 화면이 예외를 던짐. 하나라도 걸리면 PDF 대신 409가 온다.
  3. 서버는 렌더링이 끝난 뒤 렌더링 토큰이 쓰였는지 본다. 남아 있으면 화면이 데이터를 읽지 않았다는 뜻이라 실패로 끝낸다. 응답이 `%PDF-`로 시작하는지도 본다.
- 확인: 저장소에 파일이 없는 이미지를 넣은 덱은 FAILED(`RENDER_FAILED`)가 되고 파일 키가 비어 있다. 틀린 토큰으로 연 인쇄 화면은 Gotenberg가 409로 답한다([PdfRenderTests](src/test/java/com/simplyslides/pdf/PdfRenderTests.java)).

### PDF 파일: 비공개 버킷에 두고 5분짜리 주소로 받는다 (#14)
- 파일은 비공개 버킷의 `pdfs/{덱 ID}/{덱 버전}.pdf`다. 상태를 조회할 때마다 5분짜리 presigned GET 주소를 새로 만들어 준다([PdfStorage](src/main/java/com/simplyslides/pdf/PdfStorage.java)). 서명은 계산일 뿐이라 저장소에 요청이 가지 않는다.
  - 왜 공개 버킷이 아닌가: 공개 이미지의 키는 내용 해시라서 추측할 수 없지만, PDF의 키는 덱 ID와 버전이라 추측할 수 있다. 공개하면 공유 링크 없이도 덱 내용이 통째로 열린다.
  - 왜 앱이 파일을 전달하지 않는가: 수 MB 파일이 앱 메모리와 nginx를 지나가게 된다. 업로드와 같은 이유로 저장소에서 바로 받는다.
- 파일 이름은 덱 제목이다. 올릴 때 `Content-Disposition`을 파일에 함께 저장한다(한글은 `filename*=UTF-8''...`, 파일 이름에 쓸 수 없는 글자는 `_`). 제목을 바꾸면 덱 버전이 오르므로 한 버전의 파일 이름은 하나다.
- 감수한 것: 예전 버전의 PDF 파일을 지우지 않아서 덱을 고쳐 내보낼 때마다 파일이 쌓인다(정리는 #21). 주소가 새면 5분 동안은 누구나 받을 수 있다.

### PDF: Gotenberg가 열 수 있는 주소를 묶는다 (#14)
- Gotenberg는 포트를 바깥에 열지 않는다("compose: 호스트 포트는 app만 연다"). 여기에 크롬이 열 수 있는 주소의 허용 목록을 더했다(`CHROMIUM_ALLOW_LIST`): 우리 인쇄 화면과 이미지 주소뿐이고, 화면이 부르는 하위 리소스에도 적용된다.
  - 왜: 화면에 들어가는 주소는 모두 서버가 만든다. 그래도 어딘가로 다른 주소가 섞여 들면 크롬이 내부망(MySQL, Redis, 클라우드 메타데이터 주소)을 대신 찔러 주는 통로가 된다.
- nginx는 `/print`, `/print.html`, `/api/print`를 404로 끝낸다. 크롬은 내부망에서 앱으로 바로 오므로 바깥에서 올 일이 없는 경로다. 열려 있어도 렌더링 토큰 없이는 읽을 것이 없으니 두 번째 방어다([NginxProxyTests](src/test/java/com/simplyslides/deploy/NginxProxyTests.java)).
- 한계: 허용 목록은 정규식인데 이미지 주소(`IMAGE_PUBLIC_BASE_URL`)를 그대로 넣는다. 주소의 점(`.`)이 "아무 글자"로 읽혀서 목록이 조금 넓다.

### 요청 횟수 제한: Redis 고정 구간 카운터 (#13)
- 대상과 숫자(1분): 덱 생성 10, 업로드 URL 발급 60, 소재 검색 30, 소재 가져오기 30, PDF 요청 5. 넘으면 429 `RATE_LIMITED`와 `Retry-After`(이번 구간이 끝날 때까지 남은 초)다.
- 구조: 컨트롤러 메서드에 `@RateLimited(대상)`을 붙이면 인터셉터가 센다([RateLimiter](src/main/java/com/simplyslides/ratelimit/RateLimiter.java)). 제한 대상인지가 엔드포인트 바로 위에 보인다. 대상을 더하려면 이름([RateLimitTarget](src/main/java/com/simplyslides/ratelimit/RateLimitTarget.java)), 숫자(`app.rate-limit.limits.*`), 표시 세 줄이면 되고, 숫자를 빠뜨리면 앱이 뜨지 않는다.
- 세는 방법: 키 `rate:{대상}:{IP}:{몇 번째 구간}`을 요청마다 1씩 올린다. 구간이 바뀌면 키가 바뀌어 0부터 다시 센다.
  - 올리기(`INCR`)와 만료 시간 걸기(`PEXPIRE`)는 Lua 스크립트 하나로 한다. 따로 보내면 그 사이에 앱이 죽었을 때 만료 없는 키가 남는다. 올리기가 Redis 안에서 하나씩 처리되므로 한꺼번에 온 30개도 정확히 10개만 통과한다.
  - 왜 Redis인가: 앱 메모리에 세면 앱을 다시 띄울 때 횟수가 사라지고, 서버를 늘리면 서버마다 따로 센다.
  - 감수한 것(고정 구간): 구간 끝과 다음 구간 처음에 몰아 보내면 잠깐 한도의 두 배까지 통과한다. 막으려는 것은 계속되는 과한 사용이라 받아들였다. 요청 시각을 모두 기억하는 방식(슬라이딩 로그)은 정확하지만 IP마다 요청 수만큼 메모리를 쓴다.
- 누구로 세나: `request.getRemoteAddr()`, 운영에서는 nginx가 복원한 실제 클라이언트 IP다("요청은 Cloudflare를 거쳐야만 닿는다"). IPv6는 앞 64비트가 같은 주소를 한 사람으로 센다. 통신사가 가입자 한 명에게 /64 대역을 통째로 주므로, 주소 하나씩 세면 주소만 바꿔 가며 피할 수 있다([ClientKey](src/main/java/com/simplyslides/ratelimit/ClientKey.java)).
- 무엇을 세나: Security 필터 뒤, 본문 검사 앞에서 센다. 편집 토큰이 틀린 요청(401)은 세지 않고, 거절된 요청(400, 409)은 한 번으로 센다.
  - 감수한 것: 같은 버전의 PDF를 다시 받는 가벼운 요청도 PDF 횟수를 쓴다. 틀린 토큰으로 두드리는 요청은 여기서 막지 않는다(요청마다 인덱스 조회 한 번이고, 앞단 Cloudflare의 몫이다).
- Redis에 닿지 못하면 세지 않고 통과시키고 경고 로그를 남긴다. 횟수 제한은 보조 방어라서, Redis 장애가 덱 생성까지 막는 쪽이 더 나쁘다. 그동안에도 대기열과 덱당 상한은 그대로다. Redis 연결과 명령의 시간 상한을 2초로 두었다(기본 60초). 없으면 Redis가 멈췄을 때 요청이 그만큼 붙잡힌다.
- 테스트([RateLimitTests](src/test/java/com/simplyslides/ratelimit/RateLimitTests.java)): 시계를 빈으로 두어 테스트가 시계를 돌린다(1분을 기다리지 않는다). 다른 테스트는 한 IP에서 덱을 수백 개 만들기 때문에 제한을 풀어 두고 돌고(`src/test/resources/config/application.properties`), 이 테스트만 운영 숫자로 되돌린다. 배포되는 기본값(10·60·30·30·5)은 설정 파일을 직접 읽어 확인한다.

### 보안 헤더: Referrer-Policy와 Content-Security-Policy (#13)
- 모든 응답에 붙는다(화면, 정적 파일, API, 에러). Spring Security의 헤더 설정 한 곳에서 붙이고([SecurityConfig](src/main/java/com/simplyslides/common/config/SecurityConfig.java)) nginx에서는 붙이지 않아서 겹치지 않는다.
- `Referrer-Policy: no-referrer`: 공유 링크는 경로에 토큰이 있다(`/p/{공유 토큰}`). 이 헤더가 없으면 화면이 이미지 저장소 같은 다른 출처를 부를 때 그 주소가 `Referer`로 전해진다.
- `Content-Security-Policy`([ContentSecurityPolicy](src/main/java/com/simplyslides/common/config/ContentSecurityPolicy.java)): 브라우저에게 주는 허용 목록이다. 편집 토큰이 브라우저에 있어서 스크립트가 하나라도 끼어들면 곧 권한 탈취다. 첫 방어는 글자를 텍스트로만 넣는 화면 코드이고, 이 헤더는 그것이 뚫렸을 때의 두 번째 방어다.
  - `script-src 'self'`, `style-src 'self'`, `font-src 'self'`: 우리 서버의 파일만. 인라인 스크립트·스타일과 `eval`은 막힌다. 화면 파일에 인라인이 없다는 것은 테스트가 지킨다([StaticPagesTests](src/test/java/com/simplyslides/web/StaticPagesTests.java), `no-html-sinks.test.js`).
  - `img-src 'self' blob: {이미지 주소} {소재 미리보기 주소}`: `blob:`은 올리기 전에 기기의 사진을 읽어 줄일 때 쓴다. 빼면 사진 올리기가 막힌다. 소재 미리보기 주소는 `https://cdn.pixabay.com`과 `https://pixabay.com`이다(#12). 검색 결과의 미리보기만 Pixabay에서 바로 받고(약관이 허용하는 쓰임이다), 고른 사진은 우리 저장소에서 온다. `connect-src`에는 넣지 않아서 스크립트가 Pixabay로 요청을 보낼 수는 없다.
  - `connect-src 'self' {업로드 주소}`: 브라우저가 파일을 저장소에 직접 올리기 때문이다.
  - `object-src 'none'`, `base-uri 'none'`, `frame-ancestors 'none'`, `form-action 'self'`.
  - 우리 서버 밖의 출처는 이미지 주소, 소재 미리보기 주소, 업로드 주소뿐이고 설정값에서 읽는다. 로컬(MinIO)과 운영(R2)이 코드 변경 없이 맞는다.
- 한계: nginx가 직접 만드는 응답(막아 둔 경로의 404, 413, 502)에는 이 헤더가 없다. 본문이 nginx의 기본 에러 화면이라 스크립트가 없다.
- 헤더가 있는지는 [SecurityHeadersTests](src/test/java/com/simplyslides/common/config/SecurityHeadersTests.java)가, 화면이 이 정책 아래에서 막히는 것 없이 동작하는지는 브라우저로 확인했다(아래 "손으로 확인한 것 (#14 #13)").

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
- 한 장씩 보기는 다음 두 장의 이미지를 미리 받는다(#46). 보이지 않는 칸(`hidden`)에 다음 장의 `<img>`를 실제 슬라이드와 같은 `srcset`·`sizes`로 만들어 둔다. 조건이 같으니 브라우저가 같은 파일을 고르고, 넘겼을 때는 이미 받아 둔 파일을 쓴다.
  - 왜 `<link rel="preload">`가 아닌가: 어느 크기를 받을지는 `srcset`·`sizes`로 브라우저가 정한다. 같은 `<img>`를 만들면 그 선택을 다시 계산할 필요가 없고, 그리기 함수(`slideImages`)를 그대로 쓴다.
  - 두 장으로 둔 이유: 한 장이면 빠르게 두 번 넘길 때 비고, 더 늘리면 보지 않을 사진까지 받는다.
- 스크롤 보기에서 처음에 그리지 않는 장의 이미지는 `loading="lazy"`다. 200장 덱을 열어도 요청은 화면에 가까운 것부터 나간다.

### 화면: 이미지는 칸 안에 놓인 상자로 그린다 (#46)
- 이미지 칸의 크기는 레이아웃이 CSS로 정한다(표지·사진 꽉 16:9, 사진+글 8:9, 구성원 1:1). 파일이 오기 전에도 자리가 잡혀 있어서 이미지가 들어오며 화면이 밀리지 않는다.
- `<img>`는 칸 안에 절대 위치로 놓인 상자다. 상자의 왼쪽·위·폭·높이를 칸에 대한 비율로 계산해([image-fit.js](src/main/resources/static/js/image-fit.js) `imageBox`) CSS 변수 네 개로 넘긴다. 칸 밖으로 나간 부분은 칸이 자른다.
  - 채우기는 저장된 "보일 영역"(이미지에 대한 비율 사각형)이 칸에 꽉 차도록 상자를 키우고 옮긴다. 영역이 없으면 가운데다. 전체 보이기는 이미지 전체가 칸 안에 들어가게 가운데에 놓는다.
  - 왜 `object-fit`·`object-position`이 아닌가: 서버가 저장하는 것은 사각형(x, y, width, height)이다. 상자 하나를 놓는 계산이면 채우기, 전체 보이기, 임의의 사각형을 같은 식으로 그리고, 순수 함수라 브라우저 없이 시험한다.
  - 보일 영역의 비율이 칸과 다르면(레이아웃을 바꾼 뒤 등) 영역의 가운데를 지키며 줄인다. 이미지를 늘려 찌그러뜨리지 않는다.
- 기준점 버튼 3개(왼쪽·가운데·오른쪽 또는 위·가운데·아래)는 보일 영역 사각형을 만들어 저장한다(`anchorCrop`). 잘리는 축이 하나뿐이라 버튼 세 개로 충분하고, 끌어서 옮기는 편집은 만들지 않았다.
- `style` 속성 금지는 그대로다. `toDom`에 `cssVars` 길을 따로 두었다([dom.js](src/main/resources/static/js/dom.js)): 허용한 변수 이름 다섯 개만, 값은 숫자와 `#rrggbb`만 받아 `style.setProperty`로 넣는다. HTML의 `style` 속성과 달리 스크립트로 넣는 값은 인라인 스타일을 막는 CSP에 걸리지 않는다.
- 대표 색은 `<img>`의 배경색이다. 파일이 오기 전에는 그 색이 보이고, 다 받으면 걷는다(투명한 곳이 있는 PNG 뒤로 색이 비치지 않게).
- 주소는 서버 응답의 `variants[].url`만 쓴다. `srcset`에 480·1080·1920을 폭과 함께 적고, `sizes`는 "슬라이드가 화면에서 차지하는 폭 × 칸이 슬라이드에서 차지하는 폭"이다(썸네일의 사진+글 칸이면 `25vw`). 390px 3배 화면에서 표지는 1920, 사진+글은 1080, 썸네일의 사진+글은 480을 받는 것을 확인했다.
- 감수한 것: 칸의 비율이 CSS와 JS(`SLOT_RATIOS`) 두 곳에 있다. 레이아웃의 칸 모양을 바꾸면 둘을 함께 고쳐야 한다.

### 화면: 사진은 줄여서 한 장씩 올린다 (#46)
- 올리기 전에 브라우저가 긴 변 2048px로 줄인다([image-upload.js](src/main/resources/static/js/image-upload.js)). 서버가 만드는 가장 큰 크기가 1920이라 그보다 큰 원본은 화면에 쓰이지 않는다. 휴대폰 사진(12~48MP)을 그대로 올리면 전송도 느리고 서버의 디코딩 예산도 더 쓴다.
  - 형식은 바꾸지 않는다(JPEG → JPEG, PNG → PNG). 투명한 PNG가 JPEG가 되어 배경이 검게 바뀌는 일이 없다. 서버에는 줄인 뒤의 실제 형식과 크기를 보낸다(서명에 들어가는 값이다).
  - 줄이기에 실패하면(브라우저가 못 여는 파일 등) 원본을 그대로 올린다. 받을지 말지는 서버가 정한다. 화면에서 먼저 막는 것은 20MB 초과와 JPEG·PNG·WebP가 아닌 형식뿐이고, 서버와 같은 에러 코드로 안내한다.
  - 감수한 것: 저장소의 "원본"은 줄인 파일이다. 2048px보다 큰 출력이 필요해지면 다시 올려야 한다.
- 저장소로 보내는 `PUT`에는 `Authorization`을 붙이지 않는다([api.js](src/main/resources/static/js/api.js) `putFile`). 편집 토큰은 API 서버에만 간다.
- 여러 장을 고르면 한 장씩 차례로 올린다. 줄이기는 메모리를 많이 쓰고(휴대폰), 동시에 올리면 서버의 처리 대기열을 한 덱이 채운다. 처리 결과는 기다리지 않고 다음 파일로 넘어간다.
- 완료 알림이 503(`QUEUE_FULL`)이면 화면이 다시 보낸다. 파일은 이미 저장소에 있으므로 완료 알림만 다시 보내고, `Retry-After`만큼(1~30초로 제한) 기다린다. 6번까지다.
- 처리 결과는 처음 10초는 1초마다, 그 뒤는 3초마다 묻고 120초에 멈춘다. 서버의 처리 타임아웃이 30초, 대기열이 50이라 대부분 10초 안에 끝나고, 밀린 경우에만 느리게 묻는다. 멈춘 뒤에도 이미지는 "처리 중"으로 남고, 화면을 다시 열거나 탭으로 돌아오거나 패널을 열면 이어서 묻는다.
- 실패는 이유를 문장으로 보여 준다(형식이 아님, 너무 큼, 처리 시간 초과 등). 실패한 이미지는 목록에 넣지 않아 슬라이드에 넣을 수 없다.

### 화면: 이미지 패널 (#46)
- [이미지] 버튼이나 슬라이드의 이미지 칸을 누르면 아래에서 판이 올라온다([image-panel.js](src/main/resources/static/js/image-panel.js)). 사진을 누르면 지금 칸에 들어가고 판이 닫힌다. 표시 방식과 기준점은 판 안의 미리보기를 보며 바꾼다. 미리보기도 `slideTree`다.
- 사진이 필수인 레이아웃(사진 꽉, 사진+글)은 사진을 고른 뒤에 슬라이드를 만든다. 서버가 사진 없는 저장을 400으로 거절하므로, 빈 슬라이드를 먼저 만들고 채우는 순서가 불가능하다.
- 같은 파일을 다시 올리면 서버가 이미 있는 이미지의 번호를 돌려준다(#10). 화면은 요청한 번호가 아니라 응답의 번호로 목록을 고쳐서 같은 사진이 두 번 보이지 않는다.
- 쓰지 않는 사진은 목록에서 길게 눌러 지운다(아래 "화면: 사진 지우기").

#### 손으로 확인한 것 (#46)
로컬 compose, Chrome DevTools의 390x844 3배 화면.

| 확인한 것 | 방법 | 결과 |
|---|---|---|
| 올리면 처리 중이 보이고 목록에 나타난다 | 사진 5장을 한꺼번에 고르고 목록의 글자를 0.25초마다 기록 | 대기 중 → 줄이는 중 → 처리 중 → 사진 |
| 네 종류의 칸에 넣고 새로 고침 뒤에도 남는다 | 표지, 사진 꽉, 사진+글, 구성원 두 명에 넣고 캐시 없이 다시 읽음 | 칸마다 같은 자리 |
| 표시 방식과 기준점 | 버튼마다 칸과 이미지 상자의 사각형을 재서 비교 | 4:3 사진, 16:9 칸: 위 `y=0`, 가운데 `y=-0.167`, 아래 `y=-0.333`, 전체 보이기는 폭 0.75로 가운데 |
| 편집·썸네일·재생·공유가 같은 자리를 보여 준다 | 네 화면에서 같은 사각형을 잼 | 같음 |
| 실패한 파일 | GIF를 `.jpg`로 바꿔 올림 | "JPEG, PNG, WebP 사진이 아니에요…", 목록에 없음 |
| 같은 파일 두 번 | 같은 JPEG을 다시 올림 | 목록에 한 번, 슬라이드에 넣을 수 있음 |
| 503 재시도 | 대기열을 1로 줄이고 다른 덱에서 48MP PNG 12장의 완료 알림을 계속 보냄 | 503 `Retry-After: 5` → "순서를 기다리는 중" → 5초 뒤 완료 알림만 다시 보내 202. `PUT`은 한 번 |
| 다음 장 미리 받기 | 재생 첫 장에서 요청 목록 확인 | 첫 장 + 다음 두 장의 파일, 넘긴 직후 이미 받은 상태 |
| 200장 스크롤 | 서로 다른 이미지 200장 덱(사진 꽉 68장 + 구성원 6명 22장), Fast 4G, 한 화면씩 끝까지 | layout-shift 기록 0건, 스크롤 높이 변화 없음. 요청은 8건에서 시작해 끝에서 200건 |
| 회전 정보(EXIF)가 있는 사진 | Orientation 6인 4000x3000 JPEG | 세로(1536x2048)로 저장되고 세로로 보임 |
| 투명한 PNG | 표지에 전체 보이기로 넣음 | 받은 뒤 대표 색이 걷히고 슬라이드 바탕이 보임 |

### 화면: 사진 지우기 (#47)
- 패널의 사진을 길게 누르면 확인 창을 거쳐 지운다. 전체보기에서 슬라이드를 지우는 것과 같은 조작이고 같은 부품(확인 창, 삭제만 빨강)을 쓴다. 짧게 누르면 전처럼 칸에 넣는다. 타일마다 삭제 버튼을 두지 않았다. 사진을 고르려는 손가락이 삭제에 닿지 않게 하고, 3열 격자에 버튼을 얹을 자리도 없다.
  - 숨은 조작이라 목록 위에 "사진을 길게 누르면 지울 수 있어요."를 글자로 둔다. 마우스는 오른쪽 버튼, 키보드는 사진에 포커스를 두고 Delete다.
  - 길게 누르기는 [ui.js](src/main/resources/static/js/ui.js)의 `onLongPress` 하나를 전체보기와 패널이 함께 쓴다. 길게 누른 손가락을 뗄 때 따라오는 click은 거기서 삼킨다(삼키지 않으면 지우려던 사진이 칸에 들어간다).
- 슬라이드에 쓰인 사진은 서버에 보내기 전에 화면이 "3번째 장에서 쓰는 사진이라 지울 수 없어요…"로 알린다. 최종 판단은 서버가 하고, 서버의 409 `IMAGE_IN_USE`도 장 번호만 뺀 같은 문장으로 보여 준다.
- 삭제는 덱 버전을 올리므로 슬라이드 수정과 같은 줄(`mutate`)에 선다. "칸에서 사진 빼기" 저장이 서버에 닿은 뒤에 그 사진의 삭제가 간다.
- 실패한 이미지는 화면이 조용히 지운다. 슬라이드에 넣을 수 없는데 덱에 남아 이미지 수 상한(300장)을 차지하기 때문이다.
  - 패널에 실패한 이유를 문장으로 보여 주고, 패널을 닫을 때 지운다.
  - 조용한 삭제는 실패해도 알리지 않고 화면을 되돌리지도 않는다. 한 번 막히면 그만두고 다시 시도하지 않는다.
  - 덱을 열 때는 지우지 않는다. 예전에 실패해 남은 이미지를 열 때마다 치우는 방법도 만들어 봤는데 뺐다. 삭제는 덱 버전을 올리고, 덱 버전은 공유 조회의 ETag이자 PDF 캐시 키다. 조회 한 번이 삭제 요청 여러 개가 되고, 보이는 내용은 그대로인데 다음 공유 조회가 304 대신 본문 전체가 된다.
  - 감수한 것: 패널을 닫기 전에 화면을 떠났거나 닫을 때의 삭제가 막혔으면 실패한 이미지가 덱에 남아 상한에 들어간다. 올리다 만 이미지도 화면이 지우지 않아 같은 식으로 남는다. 둘 다 서버의 예약 작업이 시간을 기준으로 지운다(#50, 위 "덱 이미지 정리").
  - 주소만 받고 올리지 않은 이미지(UPLOADING)는 화면이 지우지 않는다. 다른 탭이 지금 올리는 중인 것과 구분할 수 없다.

#### 손으로 확인한 것 (#47)
로컬 compose, Chrome DevTools의 390x844 3배 터치 화면. 길게 누르기는 포인터 이벤트를 스크립트로 보내서 했다(누름 → 0.65초 → 뗌 → click).

| 확인한 것 | 방법 | 결과 |
|---|---|---|
| 쓰지 않는 사진 지우기 | 사진 두 장을 올리고 하나를 길게 누름 → 확인 창에서 삭제 | 확인 창의 처음 포커스는 취소, 삭제만 빨강. `DELETE` 204(`If-Match: "0"` → `ETag: "1"`), 목록에서 사라짐. 손을 뗄 때의 click으로 사진이 칸에 들어가지 않음 |
| 짧게 누르기, 스크롤 | 0.2초 만에 뗌 / 누른 채 30px 움직임 | 확인 창이 뜨지 않음 |
| 슬라이드에 쓰인 사진 | 표지에 넣은 사진을 길게 누름 | "1번째 장에서 쓰는 사진이라 지울 수 없어요…" 알림, 요청 없음, 패널 그대로. 같은 사진을 API로 직접 지우면 409 `IMAGE_IN_USE`이고 덱 버전 그대로 |
| 사진을 뺀 뒤 바로 지우기 | [사진 빼기] 직후 그 사진에서 Delete 키 | `PUT`(`If-Match: "5"`) 다음에 `DELETE`(`If-Match: "6"`)가 차례로 나가 둘 다 성공 |
| 실패한 파일 | GIF를 `.jpg`로 바꿔 올림 → 문장 확인 → 패널 닫기 | 닫을 때 `DELETE` 204, 이미지 목록에서 사라짐, 알림 없음 |
| 다른 곳에서 덱이 수정된 뒤 지우기 | API로 덱 제목을 바꾼 뒤(덱 버전이 오름) 마우스 오른쪽 버튼으로 삭제 | 412 → 다시 읽고 알림, 사진은 남고 바뀐 제목이 보임 |
| 전체보기의 길게 누르기(함께 쓰는 부품으로 바꿈) | 가운데 장·표지를 길게 누름, 짧게 누름, 키보드 click | 메뉴(옮기기·삭제) / 표지는 알림만 / 그 장으로 이동. 길게 누른 뒤 손을 떼도 그 장으로 가지 않음 |

### 화면: 무료 소재 검색과 넣기 (#59)
- 이미지 패널의 [무료 소재]를 누르면 "이 덱에서 쓴 이미지" 자리가 검색으로 바뀐다([stock-photos.js](src/main/resources/static/js/stock-photos.js)). 검색 → 결과 격자 → 누르면 미리보기 창 → [넣기]. 상태에서 문장과 트리를 고르는 일은 순수 함수가 하고, 요청과 창은 편집 화면이 맡는다.
- 검색은 [검색] 버튼이나 키보드의 검색(Enter)을 눌렀을 때만 보낸다. 글자를 칠 때마다 보내지 않는다.
  - 왜: 검색에는 IP 하나에 1분 30번, 그 뒤에 API 키 하나에 1분 100번(모든 사용자의 합)이라는 한도가 있다. 한글은 글자를 조합하는 동안 "ㄴ", "노", "놀"이 차례로 생기므로 칠 때마다 보내면 쓸모없는 검색이 한도를 쓰고 캐시에도 쌓인다. 잠깐 기다렸다 보내는 방식(디바운스)은 횟수를 줄일 뿐 조합 중인 글자를 가려내지 못한다.
  - 검색 줄은 대화상자의 `form` 안에 있는 제출 버튼이다. 키보드의 Enter는 브라우저가 이 버튼의 제출로 바꿔 주므로(조합 중의 Enter는 브라우저가 걸러 낸다) 키 이벤트를 직접 듣지 않는다. 제출 값이 검색이면 창을 닫지 않는다.
  - 같은 검색어(대소문자와 공백만 다른 것 포함)를 다시 누르면 보내지 않는다. 앞의 시도가 실패했으면 다시 보낸다.
  - 감수한 것: 치는 동안 결과가 바뀌는 화면보다 한 번 더 눌러야 한다.
- 다음 쪽은 [더 보기]를 눌렀을 때만 받는다. 서버가 전체 장수를 주지 않아서 20장보다 적게 오거나 25쪽이면 끝으로 보고 "마지막 사진까지 봤어요."를 보여 준다. 스크롤이 끝에 닿으면 저절로 받는 방식은 훑어보기만 해도 한도를 써서 고르지 않았다. 마지막 쪽이 꼭 20장이면 [더 보기]를 한 번 더 눌러야 끝인 줄 안다(빈 쪽 한 번).
- 검색어, 결과, 보던 위치는 편집 화면의 상태에 둔다. 패널을 닫았다 열거나 "이 덱에서 쓴 이미지"에 다녀와도 다시 검색하지 않고 보던 자리로 돌아간다. 브라우저 저장소에는 두지 않는다. 큰 미리보기 주소가 24시간 뒤 죽고, 새로 고침 뒤의 검색 한 번은 서버 캐시가 답한다.
  - 검색 줄은 한 번 만들어 두고 다시 그리지 않는다. 결과만 다시 그린다. 입력 칸을 다시 만들면 한글 조합이 끊기고 화면 키보드가 내려간다.
- 미리보기 창은 패널 위에 겹쳐 뜬다. 결과 격자가 뒤에 그대로 있어서 닫으면 보던 자리다.
  - 격자와 미리보기 창은 큰 주소(640px)를 쓰고, 받지 못하면(`onerror`) 작은 주소(150px)로 한 번 바꾼다. 주소는 Pixabay의 두 출처로 시작할 때만 `<img>`에 넣는다. `fetch`로 받지 않는다(CSP가 Pixabay를 `img-src`에만 연다).
  - 감수한 것: 한 쪽에 640px 사진 20장을 받는다. 화면에 가까워질 때 받게 했지만(`loading="lazy"`) 패널 안에서는 20장이 거의 한꺼번에 받아졌다. 선명함을 고른 값이고, 데이터를 아끼려면 격자만 작은 주소로 바꾸면 된다.
- [넣기]를 누르면 가져오기를 요청하고, 처리가 끝난 뒤(READY)에 지금 칸에 넣고 두 창을 닫는다. 그동안 버튼은 꺼지고 "가져오는 중…"이 된다.
  - 왜 끝난 뒤에 넣는가: 202 뒤에도 내려받기가 실패할 수 있다. 끝난 사진만 넣으면 실패한 사진이 슬라이드에 들어갈 길이 없고, 사진이 필수인 레이아웃에 "처리 중" 칸을 저장할 일도 없다. 올린 사진과 같은 조회(처음 10초는 1초마다)로 기다린다.
  - 감수한 것: 처리가 끝날 때까지 미리보기 창에서 기다린다. 기다리지 않고 창을 닫으면 슬라이드에는 들어가지 않고 사진은 "이 덱에서 쓴 이미지"에 남는다.
  - 두 번 가져오지 않게 하는 것 셋: 꺼진 버튼, 사진 ID마다 진행 중인 요청 하나, 이미 가져온 사진 ID는 요청 없이 바로 넣기. 그래도 겹치면 서버가 같은 파일을 하나로 합치고, 화면은 응답의 번호를 쓴다(#10).
- 안 될 때는 코드가 아니라 다음에 할 일을 한 문장으로 말한다.

  | 언제 | 문장 |
  |---|---|
  | 검색할 수 없음(200 `available: false`) | 지금은 무료 소재를 검색할 수 없어요. 잠시 뒤에 다시 검색하거나 사진을 직접 올려 주세요. |
  | 결과 없음(200, 0장) | "{검색어}"에 맞는 사진이 없어요. 검색어를 바꿔 보세요. |
  | 검색을 너무 자주(429) | 검색을 짧은 시간에 여러 번 했어요. {n}초 뒤에 다시 검색해 주세요. |
  | 사라진 사진(404) | 이 사진은 Pixabay에서 내려갔어요. 다른 사진을 골라 주세요. |
  | 지금은 가져올 수 없음(503 `STOCK_UNAVAILABLE`) | 지금은 사진을 가져올 수 없어요. {n}초 뒤에 다시 눌러 주세요. |
  | 대기열이 참(503 `QUEUE_FULL`) | 지금 처리할 사진이 많아요. 잠시 뒤에 다시 눌러 주세요. |
  | 가져오기를 너무 자주(429) | 사진을 짧은 시간에 여러 번 가져왔어요. {n}초 뒤에 다시 눌러 주세요. |
  | 덱 이미지 300장(400) | 이 발표자료의 사진이 300장이라 더 넣을 수 없어요. 쓰지 않는 사진을 지운 뒤에 다시 눌러 주세요. |
  | 내려받기 실패(202 뒤 `FAILED`) | Pixabay에서 사진을 내려받지 못했어요. [넣기]를 다시 눌러 주세요. |

  - 검색을 쓸 수 없는 동안에도 [사진 올리기]와 "이 덱에서 쓴 이미지"는 그대로 쓴다. 검색 실패가 200으로 오는 이유가 이것이다(#12).
  - 내려받기 실패는 다시 누르라고 한다. 서버가 죽은 주소의 캐시를 지워 두어서 다시 누르면 새 주소로 받는다(#12). 실패한 이미지는 패널을 닫을 때 화면이 지운다(#47).
- Pixabay가 준 글자와 주소는 믿지 않는다. 작가 이름은 텍스트 노드로만 넣는다. 링크는 `https://pixabay.com/`으로 시작할 때만 `href`에 넣고 새 창으로 연다(`rel="noopener noreferrer"`: 열린 쪽이 이 창을 건드리지 못하고, 어디서 왔는지도 모른다). 공유 링크는 경로에 토큰이 있어서, 공유 보기의 출처 링크를 눌러도 그 주소가 Pixabay로 전해지지 않게 응답 헤더(`Referrer-Policy: no-referrer`)와 링크 양쪽에서 막는다.

### 화면: 출처 표기는 그리기 모듈이 그린다 (#59)
- "Image by {작가} from Pixabay"는 `slideTree`가 슬라이드 트리의 마지막 자식으로 그린다([slide-render.js](src/main/resources/static/js/slide-render.js) `imageCredit`). 편집, 썸네일, 재생, 공유, 인쇄(PDF)가 이 함수 하나를 쓰므로 화면마다 따로 맞출 것이 없다.
  - 출처가 `PIXABAY`이고 처리가 끝난 이미지가 든 장에만 그린다. 올린 사진과 사진 없는 장에는 요소 자체가 없다.
  - 출처와 작가는 이미지에 저장된 값이다(서버가 Pixabay에서 받은 것). 슬라이드 내용에는 넣지 않는다. 사진을 바꾸면 표기도 따라 바뀌고, 사용자가 지우거나 고칠 수 없다.
- 자리는 레이아웃과 무관하게 왼쪽 아래 구석이다. 오른쪽 아래에는 편집 화면의 추가 버튼이 있다. 사진 한 장 레이아웃의 설명 글자가 왼쪽 아래에 있어서 그 바로 밑에 붙는다.
  - 구성원처럼 한 장에 Pixabay 사진이 여럿이면 사진마다 하나씩 같은 자리에 이어 쓴다(같은 사진은 한 번). 사진 옆에 하나씩 붙이면 레이아웃마다 자리를 따로 정해야 하고 이름·역할 글자와 부딪힌다.
- 모양: 슬라이드 바탕색 띠 위에 보조 글자색, 크기는 슬라이드 폭의 1.8%(`cqi`). 사진 위에 글자만 얹으면 밝은 사진에서 읽히지 않는데, 그림자를 쓰지 않는 것이 디자인 규칙이라 띠를 깔았다.
  - 감수한 것: 휴대폰을 세로로 든 편집 화면(슬라이드 폭 390px)에서 7px다. 발표 화면과 PDF에서 읽히는 크기에 맞췄고, 슬라이드의 주인공은 메시지라서 더 키우지 않았다. 썸네일(폭 179px)에서는 3px라 읽히지 않는다. 그래도 숨기지 않는다. 숨기면 "어느 화면에서나 같은 그림"이 깨지고 조건이 하나 는다.
- 링크는 받아 보는 사람의 화면에서만 건다. 공유 보기와 PDF에서는 작가 이름(작가 페이지)과 "Pixabay"(사진 페이지)가 링크이고, 편집 화면과 거기서 연 재생에서는 글자다. `slideTree`의 `links` 옵션 하나로 가른다.
  - 왜: 편집 화면에서 슬라이드를 누르는 것은 고치기다. 발표자가 재생 중에 구석을 눌렀다고 새 창이 뜨면 안 된다.
  - 표기의 글자는 누르기를 받지 않고(`pointer-events: none`) 링크만 받는다. 편집 화면에서 그 자리를 눌러도 밑의 사진 칸이 눌린다. 공유 보기에서 링크를 누르면 다음 장으로 넘어가지 않는다(재생 모듈이 `<a>`에서 온 탭을 건너뛴다).
  - PDF에는 크롬이 `<a>`를 링크 주석으로 넣는다. 인쇄 화면은 조작이 없으므로 `links: true`만 주면 된다.

#### 손으로 확인한 것 (#59)
로컬 compose(운영과 같은 숫자의 횟수 제한, 보안 헤더 켜짐), Chrome DevTools의 390x844 3배 터치 화면. 화면 상태는 검색어로 상황을 고르는 가짜 Pixabay로 만들었고, 마지막에 실제 Pixabay로 한 번 더 봤다. 누르기는 스크립트로 click을 보냈다(Enter 검색만 실제 키 입력). `securitypolicyviolation` 이벤트를 처음부터 끝까지 모았다.

| 확인한 것 | 방법 | 결과 |
|---|---|---|
| 검색해서 넣기(실제 Pixabay) | `노란 꽃` 검색 → 첫 사진 미리보기 → [넣기] | 20장(640px, `pixabay.com`), 미리보기 640px. `POST` 202 → 조회 1번 → `PUT`. 두 창이 닫히고 슬라이드 왼쪽 아래에 "Image by blizniak from Pixabay". 콘솔 오류와 CSP 위반 0건 |
| 한글과 영어, 이어 보기(실제 Pixabay) | `노란 꽃`, `mountain lake`, [더 보기] | 20장씩, [더 보기] 뒤 40장 |
| 키보드로 검색 | 입력 칸에 치고 Enter | 검색 1번, 패널은 열린 채 |
| 같은 검색어 다시 | `three` 뒤에 `" THREE "` | 요청 1번 그대로 |
| 끝까지 넘기기 | 20, 20, 5장을 주는 검색어에서 [더 보기] 두 번 | 45장, 버튼이 사라지고 "마지막 사진까지 봤어요." 요청 3번. 받는 중에 또 눌러도 요청 하나이고 포커스가 버튼에 남음 |
| 결과가 7장 | 7장을 주는 검색어 | 7장과 "마지막 사진까지 봤어요.", [더 보기] 없음 |
| 기억 | 900px 내린 뒤 패널을 닫고 다시 열어 [무료 소재] | 패널은 "이 덱에서 쓴 이미지"로 열림. 검색어, 45장, 위치 900px 그대로. 요청 없음 |
| 큰 미리보기 주소가 죽음 | 처음 두 장의 640px 주소를 없는 주소로 줌 | 격자와 미리보기 창 모두 150px 사진으로 남음 |
| 검색할 수 없음 | Pixabay가 500 / Pixabay가 429(그 뒤 다른 검색어도) / 키를 비우고 띄움 | 셋 다 "지금은 무료 소재를 검색할 수 없어요…". [사진 올리기]는 켜져 있고, "이 덱에서 쓴 이미지"로 돌아가 사진을 칸에 넣음. 키가 없어도 캐시에 있는 검색어는 20장 |
| 결과 없음 | 0장을 주는 검색어 | "\"empty\"에 맞는 사진이 없어요. 검색어를 바꿔 보세요." |
| 검색을 너무 자주 | 같은 IP로 1분 한도를 채운 뒤 검색 | 429 → "검색을 짧은 시간에 여러 번 했어요. 14초 뒤에 다시 검색해 주세요." 다시 누르면 다시 요청 |
| 가져오기 실패 넷 | 사라진 사진(404) / Pixabay 500(503, `Retry-After: 10`) / 한도를 채운 뒤(429) / 내려받을 주소가 죽음(202 뒤 `FAILED`) | 위 표의 문장이 각각 보이고 [넣기]가 다시 켜짐. 슬라이드에 사진이 들어가지 않음. 실패한 이미지는 패널을 닫을 때 `DELETE` 204 |
| 가져오기 실패 둘 | 대기열이 참(503), 300장(400): 서버에서 만들기 어려워 브라우저에서 응답만 바꿔 넣음 | 문장이 각각 보임. 서버가 실제로 이 응답을 준 것은 아님 |
| 연달아 누르기 | [넣기]를 두 번 | `POST` 1번 |
| 이미 가져온 사진 | 같은 사진을 다시 [넣기] | `POST` 없이 닫힘 |
| 파일이 같은 다른 사진 | 내용이 같은 사진을 다른 ID로 가져옴 | 서버가 합친 번호로 칸에 들어감 |
| 가져오는 중에 미리보기 닫기 | [넣기] 직후 [닫기] | 슬라이드 그대로, 패널은 열린 채 |
| 출처 표기의 자리 | 표지·사진 한 장·사진+글·구성원 셋에 Pixabay 사진, 뒤표지에 올린 사진을 넣고 편집(폭 390px), 전체보기(179px), 재생, 공유, 인쇄 화면에서 슬라이드와 표기의 사각형을 잼 | 다섯 화면 모두 왼쪽 1%, 아래 1%. 구성원 장은 셋이 한 줄. 올린 사진의 장과 사진 없는 장에는 없음 |
| 링크 | 편집·재생 / 공유 / PDF | 편집·재생은 링크 0개. 공유는 작가와 Pixabay가 링크(`target="_blank"`, `rel="noopener noreferrer"`)이고 링크를 눌러도 장이 넘어가지 않음. PDF는 Pixabay 사진이 든 4쪽에만, 쪽의 왼쪽 아래에 링크 주석이 있음(파일을 읽어 확인) |
| 믿지 않는 값 | 작가 이름 `<img src=x onerror=alert(1)>`, 작가 링크 `https://evil.example/…` | 격자와 미리보기 창에 글자 그대로 보이고 `img[src=x]` 0개. 링크는 서버가 저장하지 않아 글자만 |
| CSP 위반 | 검색 → 미리보기 → 넣기 → 전체보기 → 재생 → [PDF], 공유, 인쇄 화면 | 0건. 인쇄 화면은 렌더링 토큰이 한 번만 쓰이므로 공유 조회 응답을 대신 넣어 같은 헤더 아래에서 열었다 |

- 확인하면서 고친 것: 긴 작가 이름이 격자의 칸을 넓혀 3열이 깨졌다(칸에 `min-width: 0`). 내려받기 실패 문장이 "무료 소재에서 다시 넣어 주세요"였는데 미리보기 창에서는 [넣기]를 다시 누르면 되므로 문장을 나눴다. 공유 보기의 링크는 글자 높이(8px)만 눌려서 위아래로 넓혔다.
- 실제 Pixabay API는 4번 불렀다(검색 4). 가져오기는 검색 결과의 사진이라 조회 0번이고 이미지 서버 요청만 2번이다.
- 확인하지 못한 것: 진짜 휴대폰과 Safari(화면 키보드의 검색 키, 한글 조합 중의 Enter, 손가락으로 누르는 링크의 크기), Gotenberg 안의 크롬 콘솔, 운영 주소에서의 미리보기. 배포한 뒤에 본다.

### 화면: 레이아웃 바꾸기 (#63)
- 만든 장의 레이아웃은 슬라이드 아래 줄(`3 / 12 · 한 문장`)의 레이아웃 이름을 눌러 바꾼다. 서버는 처음부터 같은 PUT으로 레이아웃 변경을 받고 있었고(#6) 화면만 없었다. 그동안은 지우고 다시 만들어야 했다.
  - 아래 고정 버튼 4개에 더하지 않았다. 그 줄은 가장 자주 쓰는 것만 둔다. 전체보기의 길게 누르기 판에도 두지 않았다. 숨은 조작이고, 바꾼 결과를 보려면 그 장으로 다시 가야 한다. 슬라이드 아래에는 이미 레이아웃 이름이 적혀 있어서 그것을 버튼으로 만들었다.
  - 버튼이 있는 장과 글자뿐인 장의 줄 높이를 같게 두었다. 다르면 장을 넘길 때마다 슬라이드가 위아래로 움직인다.
- 강조 레이아웃 4종(한 문장, 사진 꽉, 사진+글, 큰 숫자)끼리만 바꾼다. 네 레이아웃은 글 칸과 사진 칸이 하나씩 대응한다. 구성원·목차는 목록이라 "첫 항목만 옮길지, 이름을 항목으로 볼지"를 따로 정해야 하고, 표지의 레이아웃은 서버가 막는다.
  - 감수한 것: 구성원·목차 장은 여전히 지우고 새로 만든다. 그 장들에는 버튼이 없다.
- 옮기는 규칙은 순수 함수 하나다([slide-content.js](src/main/resources/static/js/slide-content.js) `changeLayout`). 레이아웃마다 "글 칸의 순서와 사진 칸이 있는지"를 표 하나(`CHANGEABLE`)로 적고, 12가지 조합의 결과를 테스트 표로 고정했다([slide-content.test.js](src/test/js/slide-content.test.js)).
  - 글은 칸 순서대로 옮긴다(첫 글 칸 → 첫 글 칸). 큰 숫자의 숫자가 한 문장의 문장이 되는 식이다. 칸의 이름은 달라도 그 장에서 가장 크게 보이던 글이 새 장에서도 가장 크게 보인다.
  - 사진은 표시 방식(채우기 / 전체 보이기)만 가져가고 보일 영역은 버린다. 영역은 칸의 비율에 맞춰 만든 사각형이다(사진 꽉 16:9, 사진+글 8:9). 그대로 가져가면 새 칸에서 엉뚱한 곳이 잘린다. 사진을 바꿀 때 영역을 버리는 것(#46)과 같은 이유다.
- 서버가 거절할 요청은 만들지 않는다. 바뀔 레이아웃의 필수 글이 비어 있으면 한 칸을 입력받고, 필수 사진이 없으면 이미지 패널을 열어 고른 사진으로 바꾼다. 새 장을 만들 때와 같은 순서, 같은 부품이다. 패널에는 "새 장에 넣을 사진을 고르는 중"과 나란히 "레이아웃을 바꾸려고 고르는 중"을 하나 더했다(`state.panel.change`). 중간에 닫으면 요청이 나가지 않는다.
- 확인은 잃는 것이 있을 때만 묻는다. 받을 칸이 없는 칸이라도 비어 있으면 묻지 않는다. 문장은 글과 사진을 구분한다. 글은 되돌릴 수 없고, 사진은 "이 덱에서 쓴 이미지"에 남는다. 확인 버튼은 빨강이 아니다(빨강은 삭제에만 쓴다).
- 저장은 글자를 고칠 때와 같은 줄(`mutate`)에 서고 같은 PUT이다. 다른 곳에서 먼저 수정됐으면 412를 받고 다시 읽는다.

#### 손으로 확인한 것 (#63)
로컬(`./gradlew bootTestRun`), 헤드리스 Chrome의 390x844 3배 터치 화면. 스크립트로 버튼을 누르고, 단계마다 `GET /api/deck`으로 서버에 저장된 레이아웃과 내용을 비교했다. 덱은 API로 만들었다(한 문장, 큰 숫자 + 설명, 캡션 없는 사진 꽉, 구성원, 목차).

| 확인한 것 | 방법 | 결과 |
|---|---|---|
| 버튼과 고르기 | 한 문장 장에서 레이아웃 이름을 누름 → 큰 숫자 | 판에 사진 꽉·사진+글·큰 숫자 세 개. 확인 창 없이 바뀌고 서버에 `BIG_NUMBER {number: "한 장에 하나만"}` |
| 버려지는 칸 확인 | 큰 숫자(숫자, 설명) → 한 문장. 취소 한 번, 바꾸기 한 번 | "빠지는 칸: 설명. 빠진 글은 되돌릴 수 없어요." 취소하면 서버 내용 그대로, 바꾸면 `STATEMENT {text: "87%"}` |
| 필수 사진이 없을 때 | 한 문장 → 사진+글. 닫기 한 번, 사진 고르기 한 번 | 이미지 패널에 "사진+글 레이아웃으로 바꾸려면 사진이 필요해요…", 지금 장의 조정 버튼은 없음. 닫으면 그대로, 고르면 `PHOTO_TEXT {image: {imageId: 1}, text: "87%"}` |
| 사진 → 사진 | 사진+글 → 사진 꽉 | 확인 창 없이 `FULL_PHOTO {image: {imageId: 1}, caption: "87%"}` |
| 사진이 버려지고 필수 글이 빌 때 | 캡션 없는 사진 꽉 → 한 문장. 입력 취소 한 번, 입력 한 번 | "빠지는 칸: 사진. 사진은 "이 덱에서 쓴 이미지"에 남아요." → "강조할 문장" 입력 창. 취소하면 그대로, 입력하면 `STATEMENT {text: "새 문장"}`. 이미지 목록은 여전히 1장 |
| 버튼이 없는 장 | 앞표지, 구성원, 목차, 뒷표지 | 줄이 글자뿐(`5 / 7 · 구성원`) |
| 줄 높이 | 버튼이 있는 장과 없는 장에서 슬라이드의 위쪽 좌표 비교 | 같음 |
| 가로 화면 | 844x390 | 슬라이드, 줄, 아래 버튼이 한 화면에 들어가고 스크롤이 생기지 않음(문서 높이 390) |

- 콘솔에는 `/favicon.ico` 404 하나뿐이다(편집 화면에 아이콘이 없어서 전부터 있던 것).
- 확인하지 못한 것: 진짜 휴대폰과 Safari. 무료 소재에서 고른 사진으로 바꾸는 길은 코드로는 같은 함수(`placeImage`)를 타지만 로컬에 API 키가 없어 눌러 보지 않았다.

### 화면: PDF 내보내기 (#14)
- [내보내기] → [PDF]를 누르면 대화상자 하나에서 "만드는 중 → 내려받기"로 바뀐다. 새 모양은 만들지 않고 앱의 버튼과 문장만 쓴다([pdf-export.js](src/main/resources/static/js/pdf-export.js)).
- PDF는 서버에 저장된 덱 버전으로 만들어진다. 그래서 보내는 중인 수정 요청이 모두 끝난 뒤에 요청한다(방금 친 글자가 빠진 PDF가 나오지 않게).
- 상태 조회: 처음 10초는 1초마다, 그 뒤로는 3초마다 묻는다. 대화상자를 닫으면 멈추고, 7분(앞의 5개가 모두 60초씩 걸려도 내 차례가 끝나는 시간)이 지나면 멈춘다. 멈춰도 작업은 서버에서 계속되어서, 다시 누르면 같은 작업을 이어서 기다리거나 끝난 것을 바로 받는다.
- 내려받기는 저장소 주소로 가는 링크다. 주소는 5분 뒤 만료되므로, 대화상자를 오래 열어 두었다 누르면 새 주소를 먼저 받는다.
- 거절과 실패는 다음에 할 일을 말한다: 처리 중인 사진(409), 대기열(503), 횟수(429, 몇 초 뒤인지), 만드는 동안 덱이 바뀜, 시간 초과.
- 인쇄 화면([print.js](src/main/resources/static/js/print.js))은 재생 화면과 같은 그리기 모듈로 한 장을 한 쪽(1280x720)에 그린다. 글자는 여기서도 텍스트로만 들어간다.

#### 손으로 확인한 것 (#14 #13)
로컬 compose(운영과 같은 숫자의 횟수 제한, 보안 헤더 켜짐), 헤드리스 크롬의 390x844 3배 터치 화면. 콘솔과 보안 로그를 처음부터 끝까지 모았다.

| 확인한 것 | 방법 | 결과 |
|---|---|---|
| PDF 만들기 | 덱을 만들고 사진 꽉 1장(4000x3000 JPEG를 올림)과 한 문장 1장을 넣은 뒤 [내보내기] → [PDF] | "만드는 중…"(누를 수 없는 버튼) → 약 1초 뒤 [PDF 내려받기]. `POST` 202 다음에 `GET` 조회 1번. 받은 파일은 4쪽, 쪽마다 16:9, 글꼴 Pretendard, 사진이 쪽에 꽉 참, 파일 이름은 덱 제목 |
| 같은 버전 다시 | 닫고 다시 [PDF] | 67ms 만에 [PDF 내려받기]. `POST` 200 한 번뿐이고 같은 파일 |
| 고친 뒤 | 한 문장 장을 하나 더 넣고 [PDF] | `POST` 202, 새 작업 ID로 조회, 새 파일 |
| 처리 중인 사진 | 처리 중인 사진 행을 넣고 덱을 고친 뒤 [PDF] | "처리 중인 사진이 있어요. 사진 처리가 끝난 뒤에 다시 만들어 주세요."와 [다시 만들기]. `POST` 409 |
| 짧은 시간에 여러 번 | 1분 안에 [PDF]를 6번 누름 | 6번째에 "PDF를 짧은 시간에 여러 번 만들었어요. 10초 뒤에 다시 만들어 주세요." `POST` 429 |
| 스크립트 문장 | 한 문장 장에 `<script>alert(1)</script>`를 입력 | 편집 화면, 전체보기, PDF에서 모두 글자로 보임. 화면에 `script` 요소가 생기지 않고 알림 창이 뜨지 않음 |
| CSP 위반 | 홈, 편집(사진 올리기 포함), 전체보기, 재생, 공유, 인쇄 화면을 차례로 엶 | 보안 로그 0건. 사진(저장소 주소)과 글꼴이 모두 뜸. 대화상자(`form method="dialog"`)도 닫힘 |
| 확인 방법 자체 | 같은 화면에 허용하지 않은 주소의 이미지와 인라인 스크립트를 일부러 넣음 | 둘 다 막히고 보안 로그에 남음(위의 0건이 "못 잡아서"가 아님) |
| 인쇄 화면을 직접 열기 | 틀린 토큰으로 `/print#...`를 엶 | 인쇄용 조회 401, 화면은 실패 신호를 주고 예외를 던짐. 내용은 아무것도 보이지 않음 |

### 화면 테스트: Node 내장 러너 (#15 #16)
- 순수 함수(그리기, 내용 고치기, 순서 바꾸기, 이 기기의 덱 목록)는 `node --test`로 시험한다([src/test/js](src/test/js)). 의존성 설치가 없고(`node_modules` 없음), Gradle `check`에 묶어 `./gradlew build` 한 번으로 서버 테스트와 함께 돈다.
- 정적 파일이 실제로 나가는지(화면 경로, 형식, 캐시 헤더, 인라인 스크립트 없음)는 서버 쪽 테스트([StaticPagesTests](src/test/java/com/simplyslides/web/StaticPagesTests.java))가 본다.
- 감수한 것: 빌드에 Node가 필요해진다. 누르기·길게 누르기·스와이프처럼 브라우저에서만 일어나는 것은 자동 테스트가 없고 손으로 확인했다.

### compose: 호스트 포트는 app만 연다
- [compose.yaml](compose.yaml)에서 바깥으로 여는 포트는 app 하나다. MinIO는 로컬에서 브라우저가 파일을 직접 올려야 해서 `127.0.0.1`에만 연다(같은 컴퓨터에서만 접속된다). 운영([compose.prod.yaml](deploy/compose.prod.yaml))에서는 app의 포트도 닫고 nginx 443만 연다. 운영의 이미지 저장소는 R2라서 MinIO에는 요청이 가지 않는다. MySQL, Redis, Gotenberg는 compose 내부 네트워크에서 서비스 이름으로만 접근된다.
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
- `build`가 테스트한 jar를 아티팩트로 올리고 `image`는 그 jar로 이미지를 만든다. 코드를 한 번만 빌드하고, 테스트한 jar가 그대로 배포된다. PR에서도 올려서(하루 보관) 올리는 단계가 깨지면 머지 전에 드러난다. 위 "main의 이미지 빌드가 Maven Central의 429로 실패했다".

### 배포는 서버가 받아 간다 (pull)
- 서버의 systemd 타이머가 1분마다 GHCR의 `main` 이미지를 확인한다. 이미지 라벨(`org.opencontainers.image.revision`)의 커밋 SHA가 지금 배포된 것과 다르면, 저장소를 그 커밋으로 맞추고(compose·nginx 설정) `SHA` 태그 이미지로 컨테이너를 바꾼다.
- CI는 서버에 접속하지 않는다. `deployed` job이 `https://slides.5giran.com/version`이 그 SHA가 될 때까지(최대 10분) 기다려서 배포 성공·실패를 Actions에 남긴다.
- 왜: 서버로 들어오는 배포 경로가 없다. SSH로 밀어 넣으려면 22번 포트를 GitHub Actions 러너 전체(사실상 인터넷 전체)에 열고 SSH 키와 서버 주소를 GitHub에 둬야 한다. 받아 가는 방식이면 GitHub에는 SSH 키도 서버 주소도 없고, 비밀 값이 하나도 없다. 저장소와 패키지가 공개라 서버는 인증 없이 받는다.
- 고려한 대안: SSH push(`authorized_keys`의 `command=`로 배포 스크립트 하나만 허용). 배포 로그가 Actions에 바로 보이는 장점이 있지만 위 이유로 고르지 않았다.
- 실패 처리: `docker compose up --wait`가 헬스체크 통과를 기다린다. 실패하면 직전 SHA로 되돌리고, 실패한 SHA는 자동으로 다시 시도하지 않는다. 이미지는 SHA 태그로 남아 있어 `deploy.sh <SHA>`로 언제든 되돌린다.
- 이미지는 amd64·arm64 두 가지로 만든다. jar는 아키텍처와 무관해서 한 번만 만들고, 실행 단계만 아키텍처별로 만든다. CI에서는 `build` job이 테스트한 jar를 그대로 넣는다. 로컬에서 Dockerfile로 만들 때는 Gradle 빌드가 빌드하는 기계의 플랫폼(`$BUILDPLATFORM`)에서 한 번만 돈다(arm64를 에뮬레이션으로 Gradle 빌드하면 매우 느리다). Arm 서버로 옮겨도 이미지를 다시 만들 필요가 없다.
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
- 운영 프로필(`prod`)에서 actuator는 8081에만 있고 health, metrics, scheduledtasks를 연다. nginx는 `/actuator/health`만 8081로 넘기고 나머지 `/actuator`는 404로 끝낸다. metrics와 scheduledtasks는 서버 안에서만 본다(`docker compose exec app curl localhost:8081/actuator/metrics`).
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

### 3. 큰 이미지 동시 처리: 메모리와 안정성
1. 무엇을 바꿨나: 두 단계다. (가) 픽셀 수 사전 검사, 동시 실행 2·대기열 50, 타임아웃 30초(커밋 `perf: 이미지 처리에 상한을 둠`). (나) 디코딩 메모리 예산 64MB(커밋 `perf: 디코딩 메모리에 예산을 둠`). (가)만으로는 부족하다는 것이 측정에서 나와서 (나)를 더했다.
2. 조건: 앱 컨테이너 메모리 1g, 힙 512m, CPU 2개. 6000x8000(48MP) JPEG 20장(장당 약 8MB)과 20000x20000 PNG 1장(1.2MB)을 미리 올려 두고 완료 알림 21개를 한꺼번에 보낸다. 처리하는 동안 `GET /api/deck`을 0.1초마다 부른다. 앱을 새로 띄우고 작은 이미지 한 장으로 예열한 뒤 3번씩 쟀다. 도구와 방법은 [perf/image-load](perf/image-load)에 있다. 맥(arm64) Docker Desktop에서 쟀고 저장소는 MinIO다.
3. 수치 (3회의 범위)

   | | 개선 전 | (가) 상한 | (가) + (나) 디코딩 예산 |
   |---|---|---|---|
   | 압축 폭탄 PNG | PROCESSING에 멈춤 | FAILED(`PIXEL_LIMIT_EXCEEDED`) | FAILED(`PIXEL_LIMIT_EXCEEDED`) |
   | 48MP JPEG 20장 | READY 1~2장, 나머지는 PROCESSING에 멈춤 | READY 4\~10장, FAILED 10\~16장 | READY 20장 |
   | 모두 끝나는 데 걸린 시간 | 끝나지 않음 | 9.9~17.7초 | 15.0~15.1초 |
   | `OutOfMemoryError` | 19~20건 | 10~16건 | 0건 |
   | 최대 힙 사용량 (GC 직후) | 440~468MB | 472~477MB | 327~337MB |
   | GC 멈춤 합계 (최대) | 2.2~2.3초 (154ms) | 2.7~3.8초 (113ms) | 0.9초 (83ms) |
   | 덱 조회 p95 | 22~23ms | 53~106ms | 18~35ms |
   | 덱 조회 최대 | 683~2656ms | 184~234ms | 39~81ms |
   | 컨테이너 최대 메모리 | 852~926MiB | 851~875MiB | 853~870MiB |

4. 해석
   - 개선 전: 21장이 한꺼번에 디코딩을 시작해 거의 전부 `OutOfMemoryError`로 죽었다. 죽은 이미지는 PROCESSING에 남아 화면이 끝없이 기다린다. 프로세스는 죽지 않았고 덱 조회도 실패하지 않았지만, 메모리가 바닥난 처음 몇 초 동안 응답이 최대 2.7초까지 늘었다. p95가 낮은 것은 그 뒤 60초 동안 서버가 아무 일도 하지 않았기 때문이다.
   - (가) 상한: 압축 폭탄은 헤더에서 걸러지고, 모든 이미지가 끝난 상태(READY나 FAILED)가 된다. 그러나 48MP 두 장을 동시에 통째로 풀면 힙 512MB가 모자라서 절반 넘게 실패했다. 동시 실행 수는 "몇 장"을 묶을 뿐 "몇 바이트"를 묶지 않는다.
   - (나) 디코딩 예산: 20장이 모두 READY가 되고 OOM이 없다. 살아 있는 힙이 최대 337MB(상한의 66%)에 머물고, GC 멈춤 합계가 (가)의 1/3 이하다. 처리 중에도 덱 조회 p95가 35ms 이하다.
   - 남은 한계
     - 컨테이너 최대 메모리는 세 경우 모두 850~930MiB로 상한(1g)에 가깝다. JVM은 한 번 넓힌 힙을 잘 돌려주지 않고, 힙 밖 메모리와 cwebp 프로세스가 더해진다. 컨테이너 OOM은 없었지만 여유가 150MiB쯤이라서 서버에서 다시 잰다.
     - 서버(Lightsail, amd64)가 아니라 개발용 컴퓨터에서 쟀다. 시간 값은 서버에서 더 길 것이다. 최대 힙 그래프는 그리지 않았고 GC 로그의 수치만 남겼다.
     - 계획의 1번(WebP 품질)과 2번(용량 전후)은 실제 사진 표본이 필요해서 아직 재지 않았다.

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

### 7. 소재 검색 캐시
1. 무엇을 바꿨나: 검색 결과를 Redis에 24시간 둔다(정규화한 검색어 + 페이지가 키). 커밋 `perf: 소재 검색 결과를 Redis에 24시간 캐시함`.
2. 조건: 동시 사용자 30명이 2분 동안 검색한다. 검색어는 50개이고 자주 쓰는 10개가 요청의 70%다. 사용자 한 명은 "검색 → 응답 → 1초 쉼"을 되풀이한다. Pixabay는 가짜 서버(응답 지연 300ms 고정)로 대신하고, 그 서버가 받은 호출 수를 센다. 앱 컨테이너 메모리 1g, 힙 512m, CPU 2개. 15초 예열한 뒤 3번 재고(매번 Redis를 비운다) 중앙값을 적었다. 도구와 방법은 [perf/stock-search](perf/stock-search)에 있다. 맥(arm64) Docker Desktop에서 쟀다. 개선 전은 캐시를 넣기 직전 커밋에서, 개선 후는 캐시를 넣은 커밋에서 쟀다.
3. 수치 (3회의 중앙값)

   | | 캐시 없음 | Redis 캐시 |
   |---|---|---|
   | 요청 수(2분) | 2,730 | 3,518 |
   | 응답 시간 p50 / p95 | 326ms / 340ms | 17ms / 26ms |
   | 가짜 Pixabay가 받은 호출 | 2,730 (1분에 1,365) | 70 (1분에 35) |
   | 캐시 적중률 | 0% | 98.0% |
   | 실패한 요청 | 0 | 0 |

4. 해석
   - 캐시가 없으면 모든 검색이 Pixabay까지 간다. 응답 시간은 Pixabay의 응답 시간(300ms)에 묶이고, 사용자 30명이 1분에 1,365번을 부른다. 실제 한도(API 키 하나에 1분 100회)의 13배다.
   - 캐시를 넣으면 Pixabay 호출 수가 요청 수가 아니라 "24시간 안에 처음 나온 검색어 수"를 따라간다. 3,518번 검색에 호출은 70번이었다.
   - 호출이 검색어 수(50)보다 20번 많다. 캐시가 빈 상태에서 사용자 30명이 한꺼번에 시작해서, 같은 검색어의 첫 요청 여럿이 각자 Pixabay를 불렀다. 이때는 동시 요청을 합치지 않았다. 합친 뒤의 수치는 아래 "같은 검색의 동시 요청 합치기"에 있다.
   - 환산: 측정의 사용자는 한 명이 1분에 약 45\~59번 검색한다. 캐시가 없으면 한도 100회는 이런 사용자 2명 몫이다(100 ÷ 45.5). 적중률 98.0%에서는 한 명이 1분에 Pixabay를 약 1.2번 부르므로 85명쯤이다(100 ÷ (58.6 × 0.02)). 실제 사람은 이보다 훨씬 드물게 검색한다.
   - 적중률은 검색어가 얼마나 겹치는지에 달렸다. 측정의 검색어는 50개뿐이라 높게 나왔다. 겹치지 않는 검색어만 들어오면 캐시는 한도를 지켜 주지 못한다. 그때를 위한 것이 IP별 요청 횟수 제한(분당 30)과 "Pixabay가 429를 주면 쉬기"다.
   - 캐시에서 답한 응답의 17ms는 대부분 측정 경로의 몫이다(파이썬 클라이언트가 요청마다 연결을 새로 열고, 맥의 Docker가 포트를 넘긴다). 캐시가 없을 때도 Pixabay의 300ms 위에 26ms가 붙어 있었다.
   - 남은 한계: 서버가 아니라 개발용 컴퓨터에서 쟀다. Redis 메모리는 재지 않았다. 실제 Pixabay 응답으로 본 크기는 검색 한 건이 9\~10KB(사진 20장의 주소와 작가 정보)이고, 함께 넣는 사진 정보 20건이 약 7KB다. 운영 Redis 상한(100MB)이면 검색 5천 건 남짓이고, 넘으면 오래 안 쓴 것부터 지워진다(`allkeys-lru`).

#### 같은 검색의 동시 요청 합치기 (#18)
1. 무엇을 바꿨나: 캐시에 없는 같은 검색(정규화한 검색어 + 페이지)이 동시에 여럿 오면 먼저 온 요청 하나만 Pixabay를 부르고, 나머지는 앱 메모리에서 그 결과를 기다린다. 커밋 `perf: 캐시에 없는 같은 소재 검색이 동시에 오면 Pixabay를 한 번만 부름`.
2. 조건: 환경은 위와 같다(가짜 Pixabay 응답 지연 300ms, 앱 컨테이너 메모리 1g, 힙 512m, CPU 2개, 맥 Docker Desktop). 두 가지를 쟀다. 개선 전은 합치기 직전 커밋에서, 개선 후는 합친 커밋에서 같은 명령으로 쟀다.
   - 몰림([burst.py](perf/stock-search/burst.py)): 스레드 N개가 모두 준비된 뒤 함께 출발해 같은 검색어를 보낸다. 다른 검색어로 예열한 뒤 5번 재고, 매번 Redis를 비운다. N은 50과 10이다.
   - 위의 부하 그대로([load.py](perf/stock-search/load.py)): 30명이 2분 동안, 검색어 50개, 3번 재고 중앙값.
3. 수치

   | | 합치기 전 | 합친 뒤 |
   |---|---|---|
   | 같은 검색어 동시 50개: Pixabay 호출(5회) | 50, 50, 50, 50, 50 | 1, 1, 1, 1, 1 |
   | 같은 검색어 동시 50개: 응답 시간 p50 / p95 / 최대(5회의 중앙값) | 404ms / 410ms / 411ms | 357ms / 360ms / 360ms |
   | 같은 검색어 동시 10개: Pixabay 호출(5회) | 10, 10, 10, 10, 10 | 1, 1, 1, 1, 1 |
   | 같은 검색어 동시 10개: 응답 시간 p50 / p95 / 최대(5회의 중앙값) | 337ms / 338ms / 338ms | 336ms / 336ms / 336ms |
   | 30명이 2분 동안: Pixabay 호출(3회) | 69, 66, 70 (중앙값 69) | 50, 50, 50 |
   | 30명이 2분 동안: 요청 수 / 캐시 적중률(중앙값) | 3,518 / 98.0% | 3,518 / 98.6% |
   | 30명이 2분 동안: 응답 시간 p50 / p95(중앙값) | 17ms / 26ms | 14ms / 23ms |
   | 실패한 요청 | 0 | 0 |

4. 해석
   - 같은 검색어가 몇 개 몰리든 Pixabay 호출은 1번이 됐다. 전에는 몰린 수만큼 불렀다.
   - 2분 부하에서는 호출 수가 검색어 수(50)와 같아졌다. 캐시가 있는 한 더 줄일 수 없는 값이다. 줄어든 19번은 캐시가 빈 처음 몇 초 동안 같은 검색어의 첫 요청들이 겹쳐서 부르던 것이다. 1분으로 치면 35회에서 25회다(실제 한도는 1분 100회).
   - 응답 시간을 줄이려는 변경이 아니다. 기다리는 요청도 Pixabay의 답(300ms)이 올 때까지 기다린다. 동시 50개에서 p50이 47ms 준 것은 따로 나눠 재지 않았다. 없어진 일은 Pixabay로 나가는 호출 49번과 Redis 쓰기 1,029번이다(전에는 요청 50개가 각자 21번씩 썼다). 동시 10개에서는 차이가 없다.
   - 2분 부하의 응답 시간 차이(3ms)는 회차 사이의 차이(개선 전 p50이 15\~18ms) 안이라서 변화로 읽지 않는다.
   - 남은 한계: 앱 1대일 때의 수치다. 앱이 N대면 같은 검색을 최대 N번 부른다. Pixabay가 실패할 때의 몰림은 재지 않았고, 테스트로만 확인했다(호출 1번, 기다리던 요청 모두 `available: false`). 서버가 아니라 개발용 컴퓨터에서 쟀다.

### 8. PDF 생성
1. 무엇을 정했나: 동시 렌더링 수를 1로 두고, 넘치는 요청은 5개까지 줄 세우고 나머지는 503으로 돌려보낸다. 개선 전후를 잰 것이 아니라 상한을 얼마로 둘지를 잰 것이다(동시 1·2·3개 비교).
2. 조건: Gotenberg 컨테이너 메모리 1g, 앱과 Gotenberg에 CPU 2개씩. 슬라이드 30장(사진 꽉 20장, 한 문장 8장, 표지 2장) 덱 11개. 사진은 4000x3000 JPEG이고 PDF에는 1080 크기가 들어간다. Gotenberg를 새로 띄우고 작은 덱으로 예열한 뒤, 한 개 → 같은 요청 20번 → 서로 다른 덱 10개를 한꺼번에 순서로 잰다. 거절된 요청은 `Retry-After`만큼 기다렸다가 다시 보낸다. 그동안 `GET /api/deck`을 0.05초마다 부른다. 도구와 방법은 [perf/pdf-load](perf/pdf-load)에 있다. 맥(arm64) Docker Desktop에서 쟀고 저장소는 MinIO다. 요청 횟수 제한(#13)을 넣기 전의 커밋에서 쟀다. 지금은 측정용 compose 파일이 횟수 제한을 올려 같은 방법으로 잰다.
3. 수치

   | | 동시 1개 (2회) | 동시 2개 | 동시 3개 |
   |---|---|---|---|
   | PDF 한 개(요청부터 READY까지) | 0.97\~1.00초, 파일 6.3MB | 0.97초 | 0.97초 |
   | 같은 버전 재요청(20번의 중앙값) | 2ms | 2ms | 2ms |
   | 동시 10개: 받음 / 503 | 6 / 4 | 7 / 3 | 8 / 2 |
   | 처음에 받은 것이 모두 끝남 | 5.2\~5.3초 | 4.6초 | 4.9초 |
   | 거절된 것까지 다시 보내 10개가 모두 끝남 | 13.5\~13.6초 | 12.3초 | 11.3초 |
   | Gotenberg 최대 메모리(상한 1024MiB) | 441\~459MiB | 697MiB | 927MiB |
   | 덱 조회 p95 (만드는 동안 / 쉬는 동안) | 14\~16ms / 17ms | 17ms / 15ms | 16ms / 17ms |
   | Gotenberg 재시작·OOM | 없음 | 없음 | 없음 |

4. 해석
   - 동시 실행 수를 늘려도 빨라지지 않는다. 10개가 모두 끝나는 시간은 13.6초 → 11.3초로 비슷한데, 그 차이도 대부분 `Retry-After`(10초)를 기다린 시간이다. 한 개에 걸리는 시간이 1초 안팎이라 줄이 금방 빠진다.
   - 메모리는 동시 실행 수만큼 는다. 크롬이 떠 있기만 해도 170\~200MiB이고, 30장 덱 하나를 그릴 때 250MiB쯤이 더해진다. 3개면 상한의 90%다. 가장 무거운 덱(100장, 사진 300장)은 하나만 그려도 714MiB였으므로("메모리 상한은 컨테이너별로 건다"), 둘을 함께 그리면 상한을 넘는다. 그래서 1개다.
   - 렌더링은 API 서버를 느리게 하지 않는다. 덱 조회 p95가 만드는 동안과 쉬는 동안이 같다. 크롬이 다른 컨테이너에서 돌고, 앱이 하는 일은 기다리기와 6MB 파일 한 번 올리기뿐이다.
   - 캐시: 같은 버전의 재요청은 2ms다. 행 하나를 읽고 주소에 서명만 한다. 첫 요청(약 1초)의 1/500이다.
   - `Retry-After` 10초의 근거: 가득 찬 대기열(그리는 1 + 기다리는 5)이 5초 남짓에 비었다. 더 무거운 덱이 섞여도 자리가 나도록 그 두 배로 두었다.
   - 남은 한계: 서버(Lightsail 2 vCPU, amd64)가 아니라 개발용 컴퓨터에서 쟀다. 서버에서는 앱과 Gotenberg가 CPU 2개를 나눠 쓰므로 시간이 더 길 것이다. 메모리 수치는 CPU 속도와 무관해서 근거로 쓸 수 있다고 봤다. 동시 2·3개는 한 번씩만 쟀다.

## AI 코딩 도구 활용
- Claude Code가 Issue 단위로 구현해 브랜치를 올리고, 사람이 읽고 고친 뒤 PR을 연다([CLAUDE.md](CLAUDE.md) "Issue 구현 절차").
- #2에서 맡긴 것: 버전 조사, WebP 라이브러리 후보 비교와 실험(jar 내부 확인, 컨테이너 실행, 타임아웃 시험), 호환성 테스트 작성.
- 직접 판단한 것: WebP 라이브러리, MinIO 대체 이미지, 첫 마이그레이션 내용, 패키지 이름.
- 배포·운영에서 맡긴 것: 운영 compose·nginx·배포·백업 스크립트 작성, 로컬 레지스트리로 배포 스크립트 시나리오 시험(교체, 실패 시 되돌림), 빈 volume 복구 연습, 서버 준비 스크립트를 systemd 컨테이너에서 두 번 실행해 결과가 같은지 확인.
- #5·#6·#7·#11에서 맡긴 것: 스키마, 구현, 완료 조건 문장별 테스트, 쿼리 수 측정(개선 전 구현을 먼저 만들어 재고 고쳤다). 검증은 `./gradlew build`와 동시 요청 테스트로 했다.
- #8·#9·#10에서 맡긴 것: 업로드·처리·중복 처리 구현과 완료 조건 문장별 테스트, 부하 도구 작성과 측정(상한 없는 구현을 먼저 만들어 재고, 상한을 넣고 다시 쟀다). 상한만 넣은 측정에서 절반이 여전히 실패해 디코딩 예산을 더한 것, 측정 스크립트가 "GC 직전" 힙을 재고 있어 지표를 "GC 직후"로 바꾼 것도 이 과정에서 나왔다. 직접 판단할 것: 버킷 구조, 대기열이 찼을 때의 동작, 다시 시작할 때 남은 이미지의 처리, WebP 입력의 낮은 상한.
- #15·#16에서 맡긴 것: 화면 전체(정적 파일), 순수 함수 테스트, Chrome DevTools의 휴대폰 크기 화면에서 한 동작 확인(412 뒤 다시 읽기, 글자가 HTML로 해석되지 않는지, 가로·세로 재생). 이미지와 PDF 화면은 API가 없어 응답 형식을 추측하지 않고 뺐다.
- #46에서 맡긴 것: 이미지 화면(좌표 계산, 그리기, 올리기 흐름, 패널)과 순수 함수 테스트, 브라우저에서 한 확인(위 "손으로 확인한 것" 표: 사각형을 재서 비교, 대기열을 일부러 채워 503 만들기, 200장 덱을 API로 만들어 layout-shift 기록 보기). 확인 단계에서 코드를 다시 읽고 고친 것: 기준점 사각형을 소수 여섯 자리로 줄일 때 폭과 좌표를 따로 반올림하면 오른쪽·아래 기준에서 `x + width`가 1을 넘을 수 있어, 줄인 폭에서 좌표를 다시 구하게 했다(화면에서 실패를 본 것은 아니다). 백엔드는 바꾸지 않았다.
- #47에서 맡긴 것: 삭제 API와 완료 조건 문장별 테스트, 패널의 삭제 조작, 브라우저 확인(위 "손으로 확인한 것 (#47)" 표). 직접 정한 것: 쓰이는 이미지와 처리 중인 이미지는 거절, 파일은 남김, 조작은 길게 누르기. 구현 중에 고쳐진 근거가 하나 있다. 처음에는 "행만 지우면 공유 조회가 내용이 달라졌는데도 304를 줄 수 있다"를 덱 버전을 올리는 이유로 들었는데, 코드를 읽어 보니 공유 응답에는 쓰이는 이미지만 들어가서 그런 경우는 생기지 않는다. 이유를 "ETag가 예전 값으로 되돌아가지 않게"로 고쳐 적었다. 동시성 테스트는 덱 버전 UPDATE를 뺀 구현에서 실패하는 것을 먼저 보고 믿었다.
- #14·#13에서 맡긴 것: PDF 작업·대기열·렌더링 토큰·인쇄 화면·PDF 버튼, 요청 횟수 제한과 보안 헤더, 완료 조건 문장별 테스트, 측정 도구와 측정, 브라우저 확인(위 "손으로 확인한 것 (#14 #13)" 표). 구현 전에 가장 위험한 길(크롬이 `#토큰`이 붙은 주소를 열어 데이터를 받고 글꼴과 사진을 다 그리는지)을 임시 서버와 Gotenberg로 먼저 실험했다. 빈 PDF가 200으로 오는 것과 favicon 404가 실패로 처리되는 것이 여기서 나왔다. 테스트가 모두 통과한 뒤 로컬 compose로 띄웠을 때 크롬이 `http://app:8080`을 https로 바꿔 여는 문제가 드러나 별칭으로 고쳤다(테스트 환경과 호스트 이름이 달라 테스트로는 볼 수 없었다). 동시 렌더링 수는 1·2·3개를 재서 메모리 수치로 정했다. 직접 판단할 것: 렌더링 토큰을 덱 버전에 묶는 방식, 실패한 작업을 다시 줄 세우는 방식, 횟수 제한에서 Redis 장애 때의 동작.
- #12에서 맡긴 것: Pixabay 공식 문서와 실제 응답 확인(오류 형식, 주소의 유효 시간, 한도 헤더), 검색·캐시·가져오기 구현과 완료 조건 문장별 테스트, 가짜 Pixabay 서버, 측정 도구와 측정, 실제 키로 한 확인(위 "손으로 확인한 것 (#12)" 표). 실제 API 호출은 스무 번 남짓으로 끝냈고 응답은 테스트 견본으로 저장해 다시 부르지 않았다. 확인하면서 고쳐진 근거가 둘 있다. "범위 밖 페이지는 Pixabay가 오류를 준다"고 적혀 있었는데 실제로는 26쪽이 200으로 왔고(27쪽부터 400), 없는 사진 ID는 404가 아니라 400이었다. 규칙은 그대로 두고 이유와 구분 방법을 실제에 맞게 고쳤다. 호출 수를 헤더로 세려다 같은 주소의 응답이 Pixabay 앞단 캐시에서 와서 세어지지 않는 것도 여기서 알았다. 직접 정할 것: 검색 실패를 200으로 답할지, Redis 장애 때 Pixabay를 부를지, 내려받기를 어느 스레드가 할지, 미리보기 주소를 몇 개 줄지.
- #59에서 맡긴 것: 무료 소재 화면(검색, 미리보기, 넣기)과 출처 표기, 순수 함수 테스트, 브라우저 확인(위 "손으로 확인한 것 (#59)" 표). 화면 상태마다 실제 Pixabay를 부르지 않게 검색어로 상황(0장, 500, 429, 죽은 주소, 사라진 사진)을 고르는 가짜 서버를 임시로 만들어 썼고, 실제 API는 마지막에 4번만 불렀다. 확인 단계에서 나온 것: 단위 테스트가 모두 통과한 상태에서 긴 작가 이름이 격자를 깨뜨렸다(트리는 맞고 CSS가 틀린 것이라 테스트로는 볼 수 없었다). 격자를 작은 미리보기로 바꿨다가, 명세에 "격자는 큰 것을 쓴다"와 그 이유가 이미 적혀 있는 것을 보고 되돌렸다. 직접 정한 것: 검색을 보내는 때, 기억하는 범위, 넣는 시점(처리가 끝난 뒤), 출처 표기의 자리와 모양, 링크를 거는 화면. 백엔드는 바꾸지 않았다.
- #63에서 맡긴 것: 레이아웃 바꾸기 화면, 옮기는 규칙의 순수 함수와 12가지 조합 테스트, 브라우저 확인(위 "손으로 확인한 것 (#63)" 표). v1을 마친 뒤 명세와 화면을 대조하다가 "명세에는 있는데 화면에 없는 것"으로 찾은 항목이다. 직접 정한 것: 버튼의 자리(슬라이드 아래 줄)와 범위(강조 레이아웃끼리).
- #50에서 맡긴 것: 예약 정리와 완료 조건 문장별 테스트, 인덱스 전후 측정(임시 MySQL 8.4 컨테이너에 30만 행을 넣고 `EXPLAIN ANALYZE`). 구현 전에 코드를 읽다가 범위가 달라진 곳이 하나 있다. Issue에는 "덱 버전을 올릴지"만 정하면 된다고 적었는데, 슬라이드 저장이 이미지의 상태를 보지 않아 FAILED인 이미지를 가리키는 슬라이드가 있을 수 있었다. 그래서 "쓰이는 이미지는 건너뛴다"와 덱 행 잠금이 더해졌다. 잠금이 정말 필요한지는 잠금을 빼고 동시 요청 테스트가 실패하는 것으로 확인했다.
