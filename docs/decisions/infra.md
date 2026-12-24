# 설계 결정: 컨테이너, CI, 배포, 서버

## compose: 호스트 포트는 app만 연다
- [compose.yaml](../../compose.yaml)에서 바깥으로 여는 포트는 app 하나다. MinIO는 로컬에서 브라우저가 파일을 직접 올려야 해서 `127.0.0.1`에만 연다(같은 컴퓨터에서만 접속된다). 운영([compose.prod.yaml](../../deploy/compose.prod.yaml))에서는 app의 포트도 닫고 nginx 443만 연다. 운영의 이미지 저장소는 R2라서 MinIO에는 요청이 가지 않는다. MySQL, Redis, Gotenberg는 compose 내부 네트워크에서 서비스 이름으로만 접근된다.
- 왜: Gotenberg는 받은 주소를 그대로 여는 브라우저라서 바깥에 열리면 내부망을 들여다보는 통로(SSRF)가 된다. DB와 Redis도 앱 말고는 접속할 이유가 없다.
- 앱은 `healthcheck` + `depends_on: service_healthy`로 MySQL과 Redis가 준비된 뒤에 시작한다. MySQL은 `127.0.0.1`(TCP)로 확인한다. 첫 실행 때 초기화용 임시 서버는 소켓만 열어서, 소켓으로 확인하면 준비 전에 통과하기 때문이다.
- 접속 정보와 비밀번호는 `.env` → 환경 변수로만 들어온다. `application.properties`와 `compose.yaml`에는 적지 않는다.

## 메모리 상한은 컨테이너별로 건다
- app과 Gotenberg에 각각 `mem_limit`을 건다. Gotenberg는 `memswap_limit`도 같은 값으로 걸어 스왑을 막는다. 값은 `.env`에 있다([.env.example](../../.env.example)).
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
    | app | 1g (힙 512m) | [성능 측정 계획](../perf-plan.md)의 측정 조건 |
    | Gotenberg | 1g | [가장 무거운 덱으로 잰 값](../performance.md#pdf의-사진-방법-고르기). 최대 621MiB |
    | MySQL | 768m (buffer pool 256M) | 빈 DB로 쉬는 상태에서 450MiB 안팎(대부분 performance_schema). 덱 텍스트만 담아 데이터가 256M 안에 들어간다 |
    | Redis | 128m (maxmemory 100mb) | 쉬는 상태에서 21MiB |
    | Nginx | 64m | 쉬는 상태에서 13MiB |

    합계 약 2.9GB, 남는 몫 약 0.8GB. MySQL·Redis·Nginx 상한은 [compose.prod.yaml](../../deploy/compose.prod.yaml)에, app과 Gotenberg는 `.env`에 있다.
  - Gotenberg는 슬라이드 수 상한(100장)에 사진을 넣은 덱으로 쟀다. 표와 측정 환경은 [성능 측정 8의 "Gotenberg 메모리 상한: 100장 덱"](../performance.md#gotenberg-메모리-상한-100장-덱)에 있다.
  - 왜 1g인가: 가장 무거운 덱(100장, 사진 300장)이 상한의 60%(542\~621MiB)에서 끝난다. 사진을 JPEG으로 바꿔 넣기 때문이다([PDF의 사진](pdf.md#pdf의-사진-화면에-맞는-크기를-jpeg으로-바꿔-넣는다-54)). 4GB 서버에서 Gotenberg에 더 주면 MySQL과 OS 몫이 빠듯해지므로 올리지 않았다.
  - 처음에는 PDF의 사진을 1080으로 낮춰 1g에 맞췄다. 합성 이미지로 잰 값(714MiB)이 근거였는데, 실제 휴대폰 사진으로는 1080에서도 가장 무거운 덱이 1g를 넘었다(#54에서 다시 쟀다).

## CI: PR마다 빌드와 테스트
- [ci.yml](../../.github/workflows/ci.yml)이 PR과 `main` push마다 `./gradlew build`를 돌린다. 테스트는 로컬과 똑같이 Testcontainers로 실제 MySQL, Redis, MinIO, Gotenberg를 띄운다.
- job 이름은 `build`로 고정한다. `main` 보호 규칙의 필수 체크가 이 이름을 가리킨다.
- 워크플로 권한은 읽기 전용(`contents: read`)이고, 같은 브랜치에 새 커밋이 오면 이전 실행을 취소한다. 실패하면 테스트 리포트를 내려받을 수 있게 올린다.
- `main` push에서만 `build` 뒤에 `image`(GHCR에 올리기)와 `deployed`(서버 반영 확인)가 돈다. 아래 [배포는 서버가 받아 간다](#배포는-서버가-받아-간다-pull).
- `build`가 테스트한 jar를 아티팩트로 올리고 `image`는 그 jar로 이미지를 만든다. 코드를 한 번만 빌드하고, 테스트한 jar가 그대로 배포된다. PR에서도 올려서(하루 보관) 올리는 단계가 깨지면 머지 전에 드러난다. [main의 이미지 빌드가 Maven Central의 429로 실패했다](../troubleshooting.md#main의-이미지-빌드가-maven-central의-429로-실패했다).

## 배포는 서버가 받아 간다 (pull)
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

## 요청은 Cloudflare를 거쳐야만 닿는다
- 원본 서버의 443은 Lightsail 방화벽에서 Cloudflare 대역에만 열린다. 그래도 IP로 직접 들어온 TLS 접속은 nginx가 인증서를 보여 주지 않고 끊는다(`ssl_reject_handshake`, 이름이 `slides.5giran.com`이 아닌 접속).
- 실제 클라이언트 IP: nginx는 Cloudflare 대역에서 온 요청의 `CF-Connecting-IP`만 믿는다(`set_real_ip_from`). 앱에 넘기는 `X-Forwarded-For`는 복원한 IP 하나로 **덮어쓴다**. 클라이언트가 보낸 값에 이어 붙이면 맨 앞 값을 위조할 수 있다.
- 앱은 고정 IP(172.30.0.10)를 준 nginx가 보낸 `X-Forwarded-For`만 믿는다(Tomcat `RemoteIpValve`의 `internal-proxies`). 같은 네트워크의 다른 컨테이너가 보낸 헤더는 쓰지 않는다.
- 요청 본문 상한 1MB: 이미지는 presigned URL로 R2에 바로 올라가서 API 본문은 JSON뿐이다. 더 큰 본문은 nginx가 413으로 끊어 앱까지 오지 않는다.
- 접근 로그: 앱은 복원한 IP·메서드·상태·시간만 남기고 경로는 남기지 않는다(공유 토큰이 경로에 있다). nginx 로그는 경로를 남기되 `/p/{토큰}`, `/api/p/{토큰}`의 토큰을 `***`로 가린다.
- HTTP→HTTPS 전환은 Cloudflare("Always Use HTTPS")가 한다. 원본은 80번을 열지 않는다.

## actuator는 관리 포트로 분리한다
- 운영 프로필(`prod`)에서 actuator는 8081에만 있고 health, metrics, scheduledtasks를 연다. nginx는 `/actuator/health`만 8081로 넘기고 나머지 `/actuator`는 404로 끝낸다. metrics와 scheduledtasks는 서버 안에서만 본다(`docker compose exec app curl localhost:8081/actuator/metrics`).
- 왜: nginx 경로 규칙만으로 막으면 `/x/..;/actuator/metrics`처럼 nginx와 Tomcat이 경로를 다르게 해석하는 요청이 규칙을 빠져나갈 수 있다. 8080에 actuator가 아예 없으면 어떤 경로로도 닿지 않는다.
- 확인: [NginxProxyTests](../../src/test/java/com/simplyslides/deploy/NginxProxyTests.java)가 운영 nginx 설정 파일을 그대로 nginx 컨테이너에 넣고 `prod` 프로필로 뜬 앱 앞에 세운다(운영과 다른 점은 TLS 없는 서버 블록 하나). health 200, metrics 404(앱 안에서는 200), 경로 우회 5가지가 200이 아님, 위조한 `CF-Connecting-IP`·`X-Forwarded-For` 무시, 1MB 초과 413, 버전 숨김을 확인한다.

## Redis와 MySQL 설정
- Redis: `maxmemory 100mb`, `allkeys-lru`, 저장(RDB·AOF) 끔.
  - 캐시와 요청 횟수 카운터가 같은 Redis에 있다. 가득 차면 가장 오래 쓰이지 않은 키부터 지운다. 공격 중인 IP의 카운터는 요청마다 쓰여서 지워지지 않고, 지워지는 것은 조용한 IP의 카운터와 오래된 캐시다.
  - `noeviction`은 가득 차면 쓰기가 실패해서 요청 횟수 제한 자체가 에러가 된다. `volatile-*`는 TTL 없는 키가 실수로 생기면 그 키가 메모리를 차지한 채 남는다.
  - 저장을 끈 이유: 사라져도 되는 데이터이고, 저장할 때 fork로 메모리가 순간 두 배가 될 수 있어 128m 상한에서 위험하다.
  - 감수한 것: 카운터가 지워지면 그 IP는 그 구간 동안 제한이 풀린다.
- MySQL: `innodb_buffer_pool_size=256M`, `max_connections=50`. 데이터가 작아 buffer pool 안에 모두 들어가고, 연결 수 기본값(151)은 연결마다 메모리를 써서 768m 상한에서 위험하다.

## 스왑 2GB, swappiness 10
- 컨테이너 상한 합계(약 2.9GB)가 RAM(3.8GB)에 가깝다. 순간적으로 넘칠 때 OOM으로 컨테이너가 죽는 대신 느려지게 하려고 스왑 파일 2GB를 둔다. swappiness 10이라 평소에는 거의 쓰지 않는다.
- Gotenberg는 지금처럼 `memswap_limit`으로 스왑을 막는다. PDF 렌더링이 스왑으로 느리게 성공하면 서버 전체가 느려진다.
- 감수한 것: 스왑을 쓰기 시작하면 응답이 느려진다. 그 상태가 길면 상한을 다시 정해야 한다는 신호로 본다.

## 백업: 매일 04:00, 30일 보관
- 시각: 사용자가 가장 적은 새벽 4시(KST). `--single-transaction`이라 덤프하는 동안에도 쓰기를 막지 않는다. 서버가 꺼져 있어 놓친 백업은 켜진 뒤 바로 한다(`Persistent=true`).
- 보관 30일: 한 달 안에 알아챈 실수(잘못 지운 덱 등)는 되돌릴 수 있다. 덤프가 작아 30개를 둬도 R2 무료 용량 안이다.
- 백업 토큰은 백업 버킷 하나에만 권한이 있다. 서버가 뚫려도 이미지 버킷이나 다른 버킷은 건드릴 수 없다. 대신 그 토큰으로 백업을 지울 수는 있다.
- 도구: rclone을 컨테이너로 실행한다(서버에 설치하지 않음). 접속 값은 `backup.env`에서 `--env-file`로만 넘겨 명령줄에 비밀 값이 남지 않는다.

## 복구 연습은 운영 밖의 임시 서버에서 한다 (#78)
- 고른 것: 운영과 같은 사양의 인스턴스를 잠깐 만들어 [복구 순서](../operations.md#백업과-복구)대로 되살리고 지운다. 운영 서버에서는 설정 파일 두 개를 읽기만 한다.
- 이유: 운영 서버에서 `restore.sh`를 돌리면 연습이 곧 서비스 중단이고, 마지막 백업 뒤의 데이터가 사라진다. 로컬 연습에는 서버 준비(`setup.sh`), 실제 R2, 클라우드의 CPU 제한이 없다. 이번에 나온 문제도 Lightsail에서만 보였다([새 서버의 첫 배포가 실패로 끝났는데 앱은 떠 있었다](../troubleshooting.md#새-서버의-첫-배포가-실패로-끝났는데-앱은-떠-있었다)).
- DNS를 바꾸지 않고 확인한다: 443을 열지 않고 SSH 터널로 붙어 호스트 이름만 맞춰 요청한다. 연습 서버가 밖에서 서비스로 보이지 않고, 운영으로 가는 요청이 연습 서버로 새지 않는다.
- 연습 서버에 옮기지 않는 것: Cloudflare 원본 인증서의 개인 키(연습용 인증서를 만든다), Pixabay·OpenAI 키(비운다), MySQL 비밀번호(새로 만든다). R2 값은 옮긴다. 백업을 받고 사진이 보이는지 확인하는 데 필요하다.
- 연습 서버의 백업 타이머는 끈다. 켜 두면 04:00에 연습 서버의 덤프가 운영 백업 버킷의 가장 최근 파일이 되어, 다음 `restore.sh latest`가 그것을 고른다.
- 감수한 것
  - 연습 서버의 앱은 운영의 R2 버킷을 가리킨다. 올리기와 PDF 만들기를 하면 운영 버킷에 쓰이므로 화면에서는 읽기만 한다. 사람이 지켜야 하는 규칙이다.
  - R2 값이 잠깐 두 서버에 있다. 인스턴스를 지우면 디스크도 함께 지워진다.
  - DNS 전환, 방화벽의 443 규칙, Cloudflare를 거친 요청, 운영 서버 없이 값을 다시 발급하는 일은 연습하지 않는다.
