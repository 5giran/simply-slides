# 설계 결정: 요청 횟수 제한과 보안 헤더

## 요청 횟수 제한: Redis 고정 구간 카운터 (#13)
- 대상과 숫자(1분): 덱 생성 10, 업로드 URL 발급 60, 소재 검색 30, 소재 가져오기 30, PDF 요청 5. 넘으면 429 `RATE_LIMITED`와 `Retry-After`(이번 구간이 끝날 때까지 남은 초)다.
- 구조: 컨트롤러 메서드에 `@RateLimited(대상)`을 붙이면 인터셉터가 센다([RateLimiter](../../src/main/java/com/simplyslides/ratelimit/RateLimiter.java)). 제한 대상인지가 엔드포인트 바로 위에 보인다. 대상을 더하려면 이름([RateLimitTarget](../../src/main/java/com/simplyslides/ratelimit/RateLimitTarget.java)), 숫자(`app.rate-limit.limits.*`), 표시 세 줄이면 되고, 숫자를 빠뜨리면 앱이 뜨지 않는다.
- 세는 방법: 키 `rate:{대상}:{IP}:{몇 번째 구간}`을 요청마다 1씩 올린다. 구간이 바뀌면 키가 바뀌어 0부터 다시 센다.
  - 올리기(`INCR`)와 만료 시간 걸기(`PEXPIRE`)는 Lua 스크립트 하나로 한다. 따로 보내면 그 사이에 앱이 죽었을 때 만료 없는 키가 남는다. 올리기가 Redis 안에서 하나씩 처리되므로 한꺼번에 온 30개도 정확히 10개만 통과한다.
  - 왜 Redis인가: 앱 메모리에 세면 앱을 다시 띄울 때 횟수가 사라지고, 서버를 늘리면 서버마다 따로 센다.
  - 감수한 것(고정 구간): 구간 끝과 다음 구간 처음에 몰아 보내면 잠깐 한도의 두 배까지 통과한다. 막으려는 것은 계속되는 과한 사용이라 받아들였다. 요청 시각을 모두 기억하는 방식(슬라이딩 로그)은 정확하지만 IP마다 요청 수만큼 메모리를 쓴다.
- 누구로 세나: `request.getRemoteAddr()`, 운영에서는 nginx가 복원한 실제 클라이언트 IP다([요청은 Cloudflare를 거쳐야만 닿는다](infra.md#요청은-cloudflare를-거쳐야만-닿는다)). IPv6는 앞 64비트가 같은 주소를 한 사람으로 센다. 통신사가 가입자 한 명에게 /64 대역을 통째로 주므로, 주소 하나씩 세면 주소만 바꿔 가며 피할 수 있다([ClientKey](../../src/main/java/com/simplyslides/ratelimit/ClientKey.java)).
- 무엇을 세나: Security 필터 뒤, 본문 검사 앞에서 센다. 편집 토큰이 틀린 요청(401)은 세지 않고, 거절된 요청(400, 409)은 한 번으로 센다.
  - 감수한 것: 같은 버전의 PDF를 다시 받는 가벼운 요청도 PDF 횟수를 쓴다. 틀린 토큰으로 두드리는 요청은 여기서 막지 않는다(요청마다 인덱스 조회 한 번이고, 앞단 Cloudflare의 몫이다).
- Redis에 닿지 못하면 세지 않고 통과시키고 경고 로그를 남긴다. 횟수 제한은 보조 방어라서, Redis 장애가 덱 생성까지 막는 쪽이 더 나쁘다. 그동안에도 대기열과 덱당 상한은 그대로다. Redis 연결과 명령의 시간 상한을 2초로 두었다(기본 60초). 없으면 Redis가 멈췄을 때 요청이 그만큼 붙잡힌다.
- 테스트([RateLimitTests](../../src/test/java/com/simplyslides/ratelimit/RateLimitTests.java)): 시계를 빈으로 두어 테스트가 시계를 돌린다(1분을 기다리지 않는다). 다른 테스트는 한 IP에서 덱을 수백 개 만들기 때문에 제한을 풀어 두고 돌고(`src/test/resources/config/application.properties`), 이 테스트만 운영 숫자로 되돌린다. 배포되는 기본값(10·60·30·30·5)은 설정 파일을 직접 읽어 확인한다.

## 보안 헤더: Referrer-Policy와 Content-Security-Policy (#13)
- 모든 응답에 붙는다(화면, 정적 파일, API, 에러). Spring Security의 헤더 설정 한 곳에서 붙이고([SecurityConfig](../../src/main/java/com/simplyslides/common/config/SecurityConfig.java)) nginx에서는 붙이지 않아서 겹치지 않는다.
- `Referrer-Policy: no-referrer`: 공유 링크는 경로에 토큰이 있다(`/p/{공유 토큰}`). 이 헤더가 없으면 화면이 이미지 저장소 같은 다른 출처를 부를 때 그 주소가 `Referer`로 전해진다.
- `Content-Security-Policy`([ContentSecurityPolicy](../../src/main/java/com/simplyslides/common/config/ContentSecurityPolicy.java)): 브라우저에게 주는 허용 목록이다. 편집 토큰이 브라우저에 있어서 스크립트가 하나라도 끼어들면 곧 권한 탈취다. 첫 방어는 글자를 텍스트로만 넣는 화면 코드이고, 이 헤더는 그것이 뚫렸을 때의 두 번째 방어다.
  - `script-src 'self'`, `style-src 'self'`, `font-src 'self'`: 우리 서버의 파일만. 인라인 스크립트·스타일과 `eval`은 막힌다. 화면 파일에 인라인이 없다는 것은 테스트가 지킨다([StaticPagesTests](../../src/test/java/com/simplyslides/web/StaticPagesTests.java), `no-html-sinks.test.js`).
  - `img-src 'self' blob: {이미지 주소} {소재 미리보기 주소}`: `blob:`은 올리기 전에 기기의 사진을 읽어 줄일 때 쓴다. 빼면 사진 올리기가 막힌다. 소재 미리보기 주소는 `https://cdn.pixabay.com`과 `https://pixabay.com`이다(#12). 검색 결과의 미리보기만 Pixabay에서 바로 받고(약관이 허용하는 쓰임이다), 고른 사진은 우리 저장소에서 온다. `connect-src`에는 넣지 않아서 스크립트가 Pixabay로 요청을 보낼 수는 없다.
  - `connect-src 'self' {업로드 주소} {인쇄 화면용 이미지 주소}`: 브라우저가 파일을 저장소에 직접 올리기 때문이다. 이미지 주소는 PDF 인쇄 화면이 사진을 `fetch`로 읽어 JPEG으로 바꾸기 때문이다(#54, [PDF의 사진](pdf.md#pdf의-사진-화면에-맞는-크기를-jpeg으로-바꿔-넣는다-54)). `img-src`에 이미 열려 있는 주소이고, 읽은 내용을 스크립트가 볼 수 있는지는 그 주소의 CORS가 따로 정한다.
  - `object-src 'none'`, `base-uri 'none'`, `frame-ancestors 'none'`, `form-action 'self'`.
  - 우리 서버 밖의 출처는 이미지 주소, 소재 미리보기 주소, 업로드 주소뿐이고 설정값에서 읽는다. 로컬(MinIO)과 운영(R2)이 코드 변경 없이 맞는다.
- 한계: nginx가 직접 만드는 응답(막아 둔 경로의 404, 413, 502)에는 이 헤더가 없다. 본문이 nginx의 기본 에러 화면이라 스크립트가 없다.
- 헤더가 있는지는 [SecurityHeadersTests](../../src/test/java/com/simplyslides/common/config/SecurityHeadersTests.java)가, 화면이 이 정책 아래에서 막히는 것 없이 동작하는지는 브라우저로 확인했다([손으로 확인한 기록](../verification.md#pdf-내보내기-요청-횟수-제한-보안-헤더-14-13)).
