plugins {
	java
	id("org.springframework.boot") version "4.2.0"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "com.simplyslides"
version = "0.0.1-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

repositories {
	mavenCentral()
}

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-data-redis")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.flywaydb:flyway-mysql")
	implementation(platform("software.amazon.awssdk:bom:2.59.14"))
	implementation("software.amazon.awssdk:s3")
	implementation("com.sksamuel.scrimage:scrimage-core:4.6.11")
	implementation("com.sksamuel.scrimage:scrimage-webp:4.6.11")
	// LLM 연결(메모 초안). 버전은 start.spring.io가 Spring Boot 4.2.0에 주는 값이다(docs/stack.md "LLM 연결").
	implementation(platform("org.springframework.ai:spring-ai-bom:2.1.1"))
	implementation("org.springframework.ai:spring-ai-starter-model-openai")
	runtimeOnly("com.mysql:mysql-connector-j")
	testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
	testImplementation("org.springframework.boot:spring-boot-starter-data-redis-test")
	testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.testcontainers:testcontainers-mysql")
	testImplementation("org.testcontainers:testcontainers-minio")
	// 테스트에서만 쓴다: 만들어진 PDF를 열어 쪽 수, 글자, 쪽 크기를 확인한다.
	testImplementation("org.apache.pdfbox:pdfbox:3.0.7")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
	useJUnitPlatform()
	// ErrorCodeTests가 이 문서의 에러 코드 표를 읽는다. 문서만 바뀌어도 테스트를 다시 돌린다.
	inputs.file("docs/api.md")
}

// 프론트의 순수 함수(슬라이드 그리기 모듈 등)를 Node 내장 테스트 러너로 돌린다. 의존성도 빌드 단계도 없다.
// check에 걸어서 ./gradlew build 한 번으로 서버와 프론트 테스트가 모두 돈다. Node 20 이상이 PATH에 있어야 한다.
val frontTest by tasks.registering(Exec::class) {
	group = "verification"
	description = "프론트 순수 함수 테스트 (node --test)"
	val tests = fileTree("src/test/js") { include("**/*.test.js") }
	inputs.files(tests)
	inputs.dir("src/main/resources/static/js")
	commandLine(listOf("node", "--test") + tests.files.map { it.path }.sorted())
}

tasks.named("check") {
	dependsOn(frontTest)
}
