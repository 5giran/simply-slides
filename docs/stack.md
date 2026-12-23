# 확인한 버전 (2026-12-01)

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
| MinIO | `cgr.dev/chainguard/minio@sha256:fdbc0d5b…` (RELEASE.2026-11-23) | 공식 이미지가 내려가서 대체. [호환성 문제](troubleshooting.md#minio-공식-docker-이미지를-받을-수-없다) 참고 |
| Gotenberg | `gotenberg/gotenberg:9.11-chromium` | LibreOffice가 빠진 chromium 전용 이미지 |
| 앱 빌드 / 실행 | `eclipse-temurin:25-jdk-noble` / `eclipse-temurin:25-jre-noble` | [Dockerfile](../Dockerfile). Ubuntu 24.04 기반 Temurin 25 |

컨테이너 이미지 태그는 [TestcontainersConfiguration](../src/test/java/com/simplyslides/TestcontainersConfiguration.java)(테스트)과 [compose.yaml](../compose.yaml)(실행) 두 곳에 있고 같게 유지한다.

확인 방법은 [StackCompatibilityTests](../src/test/java/com/simplyslides/StackCompatibilityTests.java) 하나다. 컨테이너 네 개를 띄운 애플리케이션 컨텍스트에서 다음을 실제로 해 본다.

- Flyway 첫 마이그레이션이 MySQL 8.4에 적용된다
- Redis에 값을 쓰고 읽는다
- AWS SDK v2로 MinIO에 버킷을 만들고 파일을 올리고 읽는다
- Gotenberg가 HTML을 PDF로 만든다
- scrimage가 품질을 지정한 손실 WebP를 만든다

## LLM 연결 (2026-12-22)

메모 초안([#74](https://github.com/5giran/simply-slides/issues/74))을 만들기 전에 확인했다.

| 구분 | 버전 | 정한 방법 |
|---|---|---|
| Spring AI (`spring-ai-starter-model-openai`) | 2.1.1 (BOM) | start.spring.io가 Spring Boot 4.2.0에 주는 버전. Spring AI 2.1이 Spring Boot 4.2 기준이다([업그레이드 문서](https://docs.spring.io/spring-ai/reference/upgrading/spring-ai-2-1.html)) |
| OpenAI Java SDK (`openai-java-core`) | 4.101.0 | Spring AI가 가져온다. Spring AI 2.1의 OpenAI 모듈은 이 SDK로 요청을 보낸다 |
| OkHttp | 4.12.0 | OpenAI Java SDK의 HTTP 클라이언트 |

| 모델 | 값 | 본 곳 (2026-12-22) |
|---|---|---|
| 모델 ID | `gpt-6-luna` (OpenAI의 가장 싼 등급) | [모델 문서](https://developers.openai.com/api/docs/models/gpt-6-luna) |
| 가격 (100만 토큰) | 입력 $0.10, 출력 $0.50 | 같은 문서의 가격표. 이전 세대 `gpt-5.6-luna`는 입력 $0.20, 출력 $1.20이다 |
| 구조화 출력 | 지원 (`response_format`의 `json_schema`, `strict`) | 같은 문서 "Supported features", [구조화 출력 문서](https://developers.openai.com/api/docs/guides/structured-outputs) |
| 추론 강도 | `none`부터 고를 수 있다. 기본값은 `medium` | 같은 문서. 설정에서 `none`으로 낮춘다 |

- 구조화 출력의 스키마에 쓸 수 없는 것(공식 문서): 맨 위는 객체여야 한다(맨 위의 `anyOf` 불가). 모든 칸이 `required`여야 해서, 선택 칸은 `null`을 허용하는 타입으로 적는다. 객체마다 `additionalProperties: false`가 필요하다. 배열의 `minItems`·`maxItems`, 문자열의 `maxLength`, `enum`은 쓸 수 있다.
- 모델 ID는 설정값(`OPENAI_MODEL`)이다. 가격과 모델 ID는 바뀌므로 모델을 바꿀 때 위 문서를 다시 본다.

가짜 LLM 서버([FakeLlm](../src/test/java/com/simplyslides/support/FakeLlm.java))를 붙여 직접 돌려 확인한 것.

| 확인한 것 | 결과 | 그래서 |
|---|---|---|
| 전체 빌드와 기존 테스트 | Spring AI를 더한 뒤 `./gradlew build` 통과 | 그대로 쓴다 |
| 자동 재시도 | 기본 설정에서 LLM이 500이나 429로 답하면 4번 부른다(SDK가 3번 다시 시도). 시간 초과도 다시 시도해서, 시간 상한 1초인 호출이 7초 걸렸다 | `spring.ai.openai.max-retries=0`. 그 뒤로는 1번 부르고 1초에 끝난다 |
| 요청마다 주는 재시도 횟수 | 요청 옵션의 `maxRetries(0)`은 듣지 않았다(여전히 4번) | 재시도는 설정(`spring.ai.openai.max-retries`)으로만 끈다 |
| 요청마다 주는 시간 상한 | 요청 옵션의 `timeout(1초)`은 들었다(4초 뒤에 답하는 서버에 1.0초 만에 실패). 연결·읽기·요청 전체에 모두 걸린다 | 호출마다 남은 시간을 계산해 넘긴다 |
| 요청마다 주는 옵션 | 옵션을 새로 만들어(`OpenAiChatOptions.builder()`) 주면 설정의 모델이 아니라 라이브러리의 기본 모델(`gpt-5.4-mini`)로 나갔다. 출력 토큰 상한과 추론 강도도 빠졌다 | 기본 옵션을 복사해 고친다(`getOptions().mutate()`). 테스트가 나간 요청의 모델과 상한을 확인한다 |
| 가짜 서버로 바꾸기 | `spring.ai.openai.base-url`만 바꾸면 된다 | 테스트와 부하 측정에 쓴다 |
| API 키 없이 시작 | 키 설정이 아예 없으면 앱이 뜨지 않는다(자동 설정이 예외를 던진다). 빈 값이면 뜬다 | 키의 기본값을 빈 값으로 둔다. 빈 키로는 LLM을 부르지 않는다 |
| 쓰지 않는 모델 | 스타터가 임베딩·이미지·음성·검열 모델의 클라이언트도 만든다 | `spring.ai.model.*=none`으로 끈다 |
| 실제 OpenAI 호출 | 모델 ID `gpt-6-luna`, 출력 형식(JSON 스키마, `strict`, 칸을 "글자 또는 null"로 적은 것과 `minItems`·`maxItems`), `reasoning_effort: none`이 첫 호출부터 받아들여졌다. 14번 불러 14번 성공([verification.md](verification.md#메모-초안-실제-llm-74)) | 그대로 쓴다 |
| 로그 | Spring AI, SDK, OkHttp의 로그를 DEBUG로 올려도 `Authorization` 헤더와 요청 본문이 찍히지 않았다 | 예외 메시지는 옮기지 않고 종류만 남긴다 |
