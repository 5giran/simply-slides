package com.simplyslides;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.Testcontainers;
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

	static final long GOTENBERG_MEMORY_LIMIT = 1024L * 1024 * 1024;

	/** 컨테이너 안에서 이 컴퓨터(테스트가 도는 호스트)를 가리키는 이름. Testcontainers.exposeHostPorts로 연 포트만 닿는다. */
	public static final String HOST_FROM_CONTAINER = "host.testcontainers.internal";

	public static final String PRIVATE_BUCKET = "private";

	public static final String PUBLIC_BUCKET = "images";

	// MinIO 공식 이미지(minio/minio)는 Docker Hub와 quay에서 내려갔다. docs/troubleshooting.md "호환성 문제와 해결" 참고.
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
		return new MinIOContainer(DockerImageName.parse(MINIO_IMAGE).asCompatibleSubstituteFor("minio/minio"))
			// MinIO는 기본으로 모든 출처의 읽기를 허락한다(CORS). 운영의 공개 버킷(R2)은 허락하지 않으므로 여기서도 막는다.
			// PDF 인쇄 화면은 사진의 픽셀을 다른 출처에서 읽는다. 이것이 허락 없이도 되는지(Gotenberg의 설정) PdfRenderTests가 본다.
			.withEnv("MINIO_API_CORS_ALLOW_ORIGIN", "https://no-cors.example");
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
	// 설정은 compose.yaml과 같게 둔다. 다른 것은 허용 목록의 주소뿐이다(운영은 app과 이미지 주소, 테스트는 호스트).
	// 메모리 상한도 운영과 같은 1g다(.env의 GOTENBERG_MEMORY_LIMIT). 가장 무거운 덱이 이 안에서 만들어지는지 PdfRenderTests가 본다.
	@Bean
	GenericContainer<?> gotenbergContainer() {
		return new GenericContainer<>(DockerImageName.parse("gotenberg/gotenberg:9.11-chromium"))
			.withExposedPorts(GOTENBERG_PORT)
			.withEnv("API_TIMEOUT", "65s")
			.withEnv("CHROMIUM_MAX_CONCURRENCY", "1")
			.withEnv("CHROMIUM_ALLOW_LIST", "^http://host\\.testcontainers\\.internal:\\d+/")
			.withEnv("CHROMIUM_DISABLE_WEB_SECURITY", "true")
			// 스왑까지 같은 값으로 묶는다(compose.yaml의 mem_limit, memswap_limit).
			.withCreateContainerCmdModifier(command -> command.getHostConfig()
				.withMemory(GOTENBERG_MEMORY_LIMIT)
				.withMemorySwap(GOTENBERG_MEMORY_LIMIT))
			// 크롬이 호스트에서 도는 앱과 MinIO에 닿아야 한다(운영에서는 같은 compose 내부망이다).
			.withAccessToHost(true)
			.waitingFor(Wait.forHttp("/health").forPort(GOTENBERG_PORT).forStatusCode(200));
	}

	// 앱이 Gotenberg를 부르는 주소와, Gotenberg의 크롬이 이미지를 받는 주소.
	// 크롬이 우리 앱을 여는 주소(app.pdf.app-base-url)는 실제 포트로 띄우는 테스트(PdfRenderTests)가 직접 넣는다.
	@Bean
	DynamicPropertyRegistrar pdfProperties(@Qualifier("gotenbergContainer") GenericContainer<?> gotenberg,
			MinIOContainer minio) {
		return registry -> {
			registry.add("app.pdf.gotenberg-url",
					() -> "http://" + gotenberg.getHost() + ":" + gotenberg.getMappedPort(GOTENBERG_PORT));
			registry.add("app.pdf.image-base-url", () -> {
				int minioPort = minio.getMappedPort(9000);
				Testcontainers.exposeHostPorts(minioPort);
				return "http://" + HOST_FROM_CONTAINER + ":" + minioPort + "/" + PUBLIC_BUCKET;
			});
		};
	}

}
