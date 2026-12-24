# 문제와 해결

## 호환성 문제와 해결

### MinIO 공식 Docker 이미지를 받을 수 없다
- 문제: `minio/minio`가 Docker Hub와 quay.io에서 모두 내려가 있다(2026-12-01 확인, `docker manifest inspect` 실패). Testcontainers `MinIOContainer`의 기본 이미지도 같은 이름이라 그대로는 뜨지 않는다.
- 해결: Chainguard가 빌드하는 `cgr.dev/chainguard/minio`로 바꾸고, `asCompatibleSubstituteFor("minio/minio")`로 `MinIOContainer`에 넘긴다.
- 무료로 받을 수 있는 태그가 `latest`뿐이라 태그 대신 다이제스트로 고정했다. 버전을 올릴 때는 [TestcontainersConfiguration](../src/test/java/com/simplyslides/TestcontainersConfiguration.java)의 다이제스트를 바꾼다.
- 고려한 대안: 커뮤니티 포크 이미지(`pgsty/minio`)는 태그로 고정할 수 있지만 배포처를 믿을 근거가 약하다. 마지막 공식 릴리스의 미러(`coollabsio/minio`)는 1년 넘게 갱신되지 않았다.
- 운영 스토리지는 Cloudflare R2라서 이 이미지는 테스트와 로컬 실행에만 쓴다.

### Gotenberg의 크롬이 `http://app:8080`을 열지 못했다
- 문제: 로컬 compose에서 PDF가 60초 뒤 시간 초과로 실패했다. Gotenberg 로그에는 우리가 넘긴 `http://app:8080/print`가 아니라 `https://app:8080/print`가 허용 목록에 막혔다고 찍혀 있었다.
- 원인: `.app`은 크롬에 "항상 HTTPS로만 여는" 최상위 도메인으로 들어 있다(HSTS preload). compose의 서비스 이름 `app`이 그 도메인으로 읽혀서 크롬이 주소를 https로 바꿨고, 앱은 TLS를 받지 않는다.
- 해결: 앱 컨테이너에 네트워크 별칭 `slides-app`을 주고 크롬에는 그 이름을 넘긴다([compose.yaml](../compose.yaml)). 서비스 이름은 nginx와 배포 스크립트가 쓰고 있어 그대로 두었다.
- 테스트에서는 드러나지 않았다. Testcontainers에서는 크롬이 `host.testcontainers.internal`이라는 다른 이름으로 앱을 연다. 운영 compose도 같은 서비스 이름을 쓰므로, 로컬 compose로 한 번 띄워 보지 않았다면 배포한 뒤에 만났을 문제다.

### Gotenberg 기본값 두 가지
- 요청 시간 상한(`API_TIMEOUT`)의 기본값이 30초다. 앱의 렌더링 상한 60초보다 짧아서 그대로 두면 Gotenberg가 먼저 끊는다. 65초로 올려 끊는 쪽이 앱이 되게 했다.
- 크롬은 화면을 열 때 `/favicon.ico`를 스스로 요청한다. 404가 나면 "리소스가 실패하면 PDF를 만들지 않는다"는 조건에 걸려 멀쩡한 화면도 409가 된다. 인쇄 화면에 아이콘 주소를 적어 두었다([print.html](../src/main/resources/static/print.html)).

### 문제는 아니었지만 달라진 것
- Spring Boot 4는 스타터 이름이 바뀌었다(`spring-boot-starter-webmvc`, `spring-boot-starter-flyway`, 기능별 `*-test` 스타터). 직접 쓰지 않고 start.spring.io가 만든 목록을 그대로 썼다.
- Testcontainers 2.x는 모듈 이름과 패키지가 바뀌었다(`org.testcontainers:testcontainers-mysql`, `org.testcontainers.mysql.MySQLContainer`).
- Gotenberg는 메이저 버전이 9다. `/health`와 `/forms/chromium/convert/html` 경로는 그대로 동작한다.
- Spring Framework 7의 `ProblemDetail`은 `type`을 따로 정하지 않으면 JSON에서 생략한다(RFC 9457: 없으면 `about:blank`). [api.md](api.md) 예시를 실제 응답에 맞췄다.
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
- 해결: 서버가 `If-Match`의 `W/`를 떼고 읽는다([DeckETag](../src/main/java/com/simplyslides/deck/DeckETag.java)). HTTP 표준에서 `If-Match`는 약한 ETag를 불일치로 보지만, 이 값은 내용을 비교하는 값이 아니라 서버가 준 버전 번호이고 약한 표시는 중간 서버가 붙인 것이라 숫자가 같으면 받는다.
- 로컬과 테스트에는 CDN이 없어서 운영에서만 드러났다.

### main의 이미지 빌드가 Maven Central의 429로 실패했다
- 문제: `main`에 머지한 뒤 `image` job이 실패해 배포가 되지 않았다. 테스트(`build` job)는 통과했다. Docker 안의 Gradle이 플러그인과 의존성을 받다가 Maven Central에서 429(Too Many Requests)를 받았다. 다시 실행한 것까지 18분 동안 네 번이 모두 429였고, 같은 주소를 러너 밖에서 받으면 200이었다.
- 원인: 코드를 두 번 빌드하고 있었다. `build` job이 테스트하며 만든 jar는 버리고, `image` job이 Docker 안에서 처음부터 다시 빌드했다. `build` job은 받은 의존성을 GitHub 캐시에 두지만, Docker 안의 Gradle은 캐시 마운트(`--mount=type=cache`)에 두었다. 러너는 실행마다 새로 떠서 마운트가 늘 비어 있고, `cache-to: type=gha`가 저장하는 것은 레이어이지 캐시 마운트의 내용이 아니다. 그래서 이미지 빌드마다 Gradle 배포판과 의존성을 전부 새로 받았다. 성공한 이전 실행의 로그에도 매번 `Downloading gradle-9.9.3-bin.zip`이 있다.
- 해결: 한 번만 빌드한다. `build` job이 테스트한 jar를 아티팩트로 올리고, `image` job은 그 jar가 든 폴더로 Dockerfile의 `build` 단계를 대신한다([ci.yml](../.github/workflows/ci.yml)의 `build-contexts`). 이미지 빌드는 Gradle을 실행하지 않아 Maven Central에 가지 않고, 테스트한 바로 그 jar가 배포된다. Dockerfile의 명령은 그대로라 로컬에서는 전처럼 소스에서 빌드한다.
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
- 고려한 대안: CSP의 `script-src`에 이 스크립트를 허용하는 것. 쓰지 않는 스크립트 때문에 허용 목록을 넓히지 않았다. 편집 토큰이 브라우저에 있어서 바깥 스크립트는 하나도 두지 않는다([보안 헤더](decisions/security.md#보안-헤더-referrer-policy와-content-security-policy-13)).
- CSP는 의도대로 동작했다. 우리가 넣지 않은 스크립트가 중간에서 끼어들었고, 실행되지 않았다.
- 로컬과 테스트에는 CDN이 없어서 운영에서만 드러났다. 배포한 뒤 운영 화면을 브라우저로 열어 콘솔을 보다가 찾았다.

### 새 서버의 첫 배포가 실패로 끝났는데 앱은 떠 있었다
- 문제: 운영 백업을 새 서버에 되살리는 연습(#78)에서, 막 만든 Lightsail 인스턴스에 `deploy.sh`를 처음 실행하자 4분 7초 뒤 `container simply-slides-app-1 is unhealthy`로 실패했다. 30초쯤 뒤 앱은 정상으로 떴고 요청도 받았다. 하지만 배포 기록은 실패로 남았다. `state/failed`에 그 커밋이 적혀 타이머가 다시 시도하지 않고, `state/current`가 없어 `restore.sh`가 복구 뒤에 앱을 다시 띄우지 않는다.
- 원인: 앱이 뜨는 데 113.9초가 걸렸다(운영 서버에서는 18.4초). 헬스체크가 기다려 주는 시간은 85초쯤이다(`start_period` 60초 + 5초 간격으로 5번 실패).
  - 느렸던 것은 CPU다. Lightsail 인스턴스는 기준선(이 요금제는 20%)을 넘는 CPU를 쌓아 둔 버스트 용량에서 꺼내 쓰고, 기준선 아래로 쓰는 동안 용량이 다시 쌓인다([AWS 문서](https://docs.aws.amazon.com/lightsail/latest/userguide/baseline-cpu-performance.html)). 막 만든 인스턴스에는 쌓인 것이 없었다. 버스트 용량은 만든 직후 6초, 5분 뒤 0초였다(같은 시각 운영 서버는 17,280초로 100%). 그동안 CPU 사용률은 5분 평균 20.0%에 붙어 있었고, 서버 안에서 본 steal(클라우드가 주지 않은 CPU 시간)은 부팅 뒤 13분 동안 36%였다.
  - 얼마 안 되는 용량은 `setup.sh`의 패키지 설치와 이미지 받기가 먼저 썼고, 앱은 기준선 속도로 시작했다.
  - 확인: 몇 분 뒤 같은 서버에서 앱 컨테이너만 다시 시작하니 19.0초였다(그동안 steal 2%). 그다음 시작은 17.9초였다. 이미지, 되살린 DB, 설정은 같았으므로 달랐던 것은 그 순간에 쓸 수 있던 CPU다. 첫 배포는 컨테이너 다섯 개가 함께 뜨는 때이기도 한데, 둘을 따로 재지는 않았다.
- 해결: `sudo docker ps`로 앱이 `healthy`인 것을 보고 `state/failed`를 지운 뒤 `deploy.sh`를 다시 실행했다. 떠 있는 컨테이너라 4초에 끝났고 `state/current`가 적혔다. 이 순서를 [복구 순서](operations.md#백업과-복구) 3번에 넣었다.
- 바꾸지 않은 것: 헬스체크가 기다리는 시간. 늘리면 새 서버의 첫 배포는 통과하지만, 깨진 이미지를 알아채고 되돌리는 시간도 그만큼 늦어진다. 평소 배포는 버스트 용량이 가득 찬 운영 서버에서 돌고 앱이 18초에 뜬다.
- 남은 것: 운영 서버도 CPU를 오래 써서 버스트 용량이 바닥난 때에 배포하면 같은 이유로 실패할 수 있다. 그때는 직전 커밋으로 되돌아가고, 그 커밋은 `state/failed`를 지울 때까지 배포되지 않는다.
- 로컬에서 한 복구 연습에서는 드러나지 않았다. 맥의 Docker에는 CPU 기준선이 없다.

## 실제 휴대폰에서 나온 문제 (#76)
iPhone(Chrome)에서 직접 써 보며 나온 세 가지다. 그전까지는 헤드리스 Chrome의 휴대폰 크기 화면으로만 확인했다. iPhone의 Chrome은 Safari와 같은 엔진(WebKit)이라 iPhone의 모든 브라우저에 해당한다. 고치면서 정한 것은 [설계 결정](decisions/frontend.md#화면-휴대폰에서-나온-문제-76)에 있다.

### 사진 칸이 없는 장에서 사진을 고르면 넣을 수 없었다
- 문제: 한 문장·큰 숫자·목차 장을 보다가 [이미지]를 눌러 사진을 고르면 "이 장에는 사진 칸이 없어요"만 떴다. 패널을 닫고 [새 장]에서 사진 레이아웃을 고른 뒤 사진을 다시 골라야 했다.
- 원인: 화면이 넣을 칸이 없으면 안내만 하고 멈추게 만들어져 있었다(`edit.js`의 `pick`). 버그가 아니라 처음 정한 동작이 실제 쓰는 순서(사진을 먼저 고른다)와 맞지 않았다.
- 해결: 그 사진이 든 "사진 꽉" 장을 지금 장 바로 뒤에 만들고 그 장으로 간다. 무료 소재의 [넣기]도 같다. 패널은 열 때 그렇게 된다고 알려 준다.

### 글자를 고치면 화면이 확대된 채로 남았다
- 문제: iPhone에서 슬라이드의 글자 칸을 눌러 고치면 화면이 커지고, 입력을 끝내도 커진 채로 남았다. PC와 헤드리스 Chrome에서는 커지지 않는다.
- 확인한 것(코드): 슬라이드 위의 입력 칸은 그 칸의 글자 크기를 물려받는다([slide.css](../src/main/resources/static/css/slide.css) `.slot-input`). 글자 크기는 슬라이드 폭에 비례한다. 폭 390px에서 기본 글자(폭의 3%)는 11.7px이고, 폭의 4.1%보다 큰 글자(큰 제목, 큰 숫자 등)만 16px을 넘는다. 대화상자의 입력 칸은 16px로 고정돼 있다.
- 원인(브라우저의 알려진 동작. 이 화면에서 따로 재 보지는 않았다): iOS의 브라우저는 글자가 16px보다 작은 입력 칸에 포커스가 가면 화면을 키우고, 포커스가 떠나도 되돌리지 않는다.
- 해결: 키우는 것은 그대로 두고, 입력이 끝났을 때 고치기 전 배율로 되돌린다. 고치기 전 배율이 1이었고 끝났을 때 1보다 크면 `viewport`의 배율 상한을 잠깐 1로 건다.
- 아직 확인하지 못한 것: 이 되돌리기가 iPhone에서 실제로 화면을 줄이는지는 실기기에서 봐야 한다. 이 수정은 iOS 시뮬레이터도 실기기도 없는 곳에서 만들었다. 되지 않으면 입력 칸을 16px로 두고 줄여 그리는 방법으로 바꾼다.

### "편집 링크 복사"를 눌러도 반응이 없었다
- 문제: iPhone에서 [내보내기] → "편집 링크 복사"를 누르면 버튼은 눌리는데 "복사했어요" 알림이 보이지 않았다. PC에서는 알림이 뜬다.
- 확인한 것: 코드로는 복사에 성공하면 알림이, 실패하면 "복사하지 못했어요" 창이 뜨게 돼 있었다. 둘 중 하나는 떠야 하는데 어느 것도 보이지 않았다. WebKit 실기기에서 재현해 보지 못해서 원인은 확정하지 못했다.
- 원인 후보(추정)와 각각에 한 일
  - 알림이 보이는 곳 밖에 그려졌다: 알림은 화면 위쪽에 고정돼 있다. 위의 확대 문제로 화면이 커진 채였다면 보이는 영역이 화면의 일부라서 알림이 그 밖에 그려진다. 두 문제는 같은 기기에서 함께 나왔다. → 복사되면 누른 버튼의 글자도 "복사했어요"로 바뀐다. 알림은 안전 영역 안에 둔다. 확대 문제도 따로 고쳤다.
  - 버튼의 `click`보다 판이 먼저 닫혔다: `closedby`를 모르는 브라우저에서는 바깥을 눌렀는지를 좌표로 판정해 손가락을 떼는 순간 닫았다. → 누른 대상이 `dialog` 자신(backdrop)일 때만 바깥으로 보고, `click`에서 닫는다.
  - 클립보드 요청이 끝나지 않았다: → 2초 상한을 두고, 넘으면 다음 방법으로 넘어간다.
  - 클립보드가 없거나 거절했다(앱 안 브라우저 등): → 기기의 공유 창을 열고, 그것도 안 되면 전처럼 링크를 길게 눌러 복사하는 창을 보여 준다.
  - 판 아래쪽 버튼이 브라우저의 아래 막대에 가렸다: 판은 이미 아래 안전 영역만큼 띄워져 있고(`.dialog--sheet`) 이 버튼은 판의 맨 아래가 아니다. 가능성이 낮다고 보고 고치지 않았다.
- 해결: 어느 후보가 맞든 누른 뒤 반응이 하나는 보이게 했다(복사 알림과 버튼 글자, 공유 창, 직접 복사하는 창 중 하나). 무엇을 보여 줄지는 순수 함수(`nextCopyStep`)가 고르고 테스트가 모든 조합을 확인한다.
- 아직 확인하지 못한 것: 어느 후보가 실제 원인이었는지, 그리고 고친 뒤 iPhone의 Safari·Chrome·앱 안 브라우저·홈 화면에 추가한 앱에서 반응이 보이는지.
- 진단 표시(임시): 후보를 가리려고, 복사 결과·공유 창·화면 배율·알림이 그려진 자리를 누른 버튼 아래에 글자로 보여 준다. 링크는 찍지 않는다. 실기기에서 확인한 뒤 지운다.
