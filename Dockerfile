# syntax=docker/dockerfile:1

# 1단계(build): JDK로 실행 가능한 jar를 만든다. 테스트는 CI가 맡으므로 여기서는 돌리지 않는다.
# jar는 아키텍처와 무관하므로 빌드하는 기계의 플랫폼($BUILDPLATFORM)에서 한 번만 만든다.
# amd64·arm64 이미지를 함께 만들 때 Gradle 빌드를 에뮬레이션(QEMU)으로 돌리지 않아서 빠르다.
# CI는 이 단계를 실행하지 않는다. 테스트한 jar가 든 폴더로 이 단계를 대신한다(ci.yml의 build-contexts).
# 그래서 단계 이름(build)과 jar 경로(/workspace/build/libs)를 바꾸면 ci.yml도 함께 바꾼다. 로컬에서는 이 단계가 그대로 돈다.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk-noble AS build
WORKDIR /workspace
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY src/main src/main
# Gradle 배포판과 의존성을 BuildKit 캐시에 두어 다음 빌드에서 다시 받지 않는다(같은 기계에서 다시 만들 때만 남는다).
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon bootJar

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
