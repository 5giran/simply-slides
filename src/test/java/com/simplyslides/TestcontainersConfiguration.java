package com.simplyslides;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MinIOContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 테스트와 로컬 실행(TestSimplySlidesApplication)이 함께 쓰는 외부 의존 컨테이너.
 * 이미지 태그는 여기 한 곳에서만 고정한다(latest 금지).
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	static final int GOTENBERG_PORT = 3000;

	public static final String PRIVATE_BUCKET = "private";

	public static final String PUBLIC_BUCKET = "images";

	// MinIO 공식 이미지(minio/minio)는 Docker Hub와 quay에서 내려갔다. README "호환성 문제" 참고.
	// Chainguard 이미지는 무료 태그가 latest뿐이라 다이제스트로 고정한다(RELEASE.2026-11-23T00-10-37Z).
	private static final String MINIO_IMAGE = "cgr.dev/chainguard/minio@sha256:fdbc0d5b977a24ad86a8525f49c6bec64fe869742f92b9009957e67f80729ae4";

	@Bean
	@ServiceConnection
	MySQLContainer mysqlContainer() {
		return new MySQLContainer(DockerImageName.parse("mysql:8.4"));
	}

	@Bean
	@ServiceConnection(name = "redis")
	GenericContainer<?> redisContainer() {
		return new GenericContainer<>(DockerImageName.parse("redis:8.12")).withExposedPorts(6379);
	}

	@Bean
	MinIOContainer minioContainer() {
		return new MinIOContainer(DockerImageName.parse(MINIO_IMAGE).asCompatibleSubstituteFor("minio/minio"));
	}

	// MinIO는 @ServiceConnection이 없어서 접속 값을 직접 넣는다(운영에서는 환경 변수가 하는 일).
	// 앱이 시작하면서 버킷 두 개를 만든다(app.storage.create-buckets).
	@Bean
	DynamicPropertyRegistrar storageProperties(MinIOContainer minio) {
		return registry -> {
			registry.add("app.storage.endpoint", minio::getS3URL);
			registry.add("app.storage.presign-endpoint", minio::getS3URL);
			registry.add("app.storage.region", () -> "us-east-1");
			registry.add("app.storage.access-key", minio::getUserName);
			registry.add("app.storage.secret-key", minio::getPassword);
			registry.add("app.storage.private-bucket", () -> PRIVATE_BUCKET);
			registry.add("app.storage.public-bucket", () -> PUBLIC_BUCKET);
			registry.add("app.storage.create-buckets", () -> true);
			registry.add("app.image.public-base-url", () -> minio.getS3URL() + "/" + PUBLIC_BUCKET);
		};
	}

	// Gotenberg는 Testcontainers 전용 모듈이 없어서 GenericContainer로 띄운다.
	// LibreOffice가 빠진 chromium 전용 이미지를 쓴다(HTML → PDF만 필요).
	@Bean
	GenericContainer<?> gotenbergContainer() {
		return new GenericContainer<>(DockerImageName.parse("gotenberg/gotenberg:9.11-chromium"))
			.withExposedPorts(GOTENBERG_PORT)
			.waitingFor(Wait.forHttp("/health").forPort(GOTENBERG_PORT).forStatusCode(200));
	}

}
