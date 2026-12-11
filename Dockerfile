# syntax=docker/dockerfile:1

# 1단계(build): JDK로 실행 가능한 jar를 만든다. 테스트는 CI가 맡으므로 여기서는 돌리지 않는다.
# jar는 아키텍처와 무관하므로 빌드하는 기계의 플랫폼($BUILDPLATFORM)에서 한 번만 만든다.
# amd64·arm64 이미지를 함께 만들 때 Gradle 빌드를 에뮬레이션(QEMU)으로 돌리지 않아서 빠르다.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk-noble AS build
WORKDIR /workspace
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
# Gradle 배포판과 의존성을 소스보다 먼저 받는다. 받은 것은 이 레이어에 남는다.
# 위에서 복사한 빌드 파일이 그대로면 Docker가 이 레이어를 캐시에서 꺼내 쓰므로, 소스만 바뀐 빌드는 Maven Central에 가지 않는다.
# 캐시 마운트(--mount=type=cache)는 쓰지 않는다. CI 러너는 매번 새로 떠서 마운트가 늘 비어 있고, 레이어 캐시(type=gha)에도 실리지 않는다.
RUN ./gradlew --no-daemon downloadDependencies
COPY src/main src/main
RUN ./gradlew --no-daemon bootJar

# 2단계: 실행에는 JRE만 넣는다. 이 단계는 대상 아키텍처마다 만든다. 컴파일러와 소스가 빠져 이미지가 작아진다.
FROM eclipse-temurin:25-jre-noble
# 컨테이너 헬스체크(compose.yaml)가 쓰는 curl. 베이스 이미지에 없다.
RUN apt-get update \
	&& apt-get install -y --no-install-recommends curl \
	&& rm -rf /var/lib/apt/lists/*
# root가 아닌 사용자로 실행한다. 앱이 뚫려도 컨테이너 안에서 할 수 있는 일이 줄어든다.
RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
COPY --from=build /workspace/build/libs/*.jar app.jar
USER app
EXPOSE 8080
# 힙 크기 같은 JVM 옵션은 이미지에 굽지 않고 JAVA_TOOL_OPTIONS 환경 변수로 받는다(compose.yaml).
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
