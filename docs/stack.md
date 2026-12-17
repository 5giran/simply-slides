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
