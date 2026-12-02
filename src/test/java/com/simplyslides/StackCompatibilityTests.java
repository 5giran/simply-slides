package com.simplyslides;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MinIOContainer;

import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.webp.WebpWriter;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * Issue #2 완료 조건: 고정 스택 전체가 Java 25 + Spring Boot 4.x에서 함께 동작하는지 확인한다.
 * 컨텍스트 하나와 컨테이너 네 개(MySQL, Redis, MinIO, Gotenberg)를 모든 테스트가 함께 쓴다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class StackCompatibilityTests {

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	StringRedisTemplate redisTemplate;

	@Autowired
	MinIOContainer minio;

	@Autowired
	@Qualifier("gotenbergContainer")
	GenericContainer<?> gotenberg;

	@Test
	void 애플리케이션_컨텍스트가_뜬다() {
	}

	@Test
	void MySQL_버전은_8_4다() {
		String version = jdbcTemplate.queryForObject("SELECT VERSION()", String.class);

		assertThat(version).startsWith("8.4.");
	}

	@Test
	void 이모지가_깨지지_않고_저장된다() {
		jdbcTemplate.execute("CREATE TABLE emoji_check (v VARCHAR(10))");
		try {
			jdbcTemplate.update("INSERT INTO emoji_check VALUES (?)", "🎉");

			String saved = jdbcTemplate.queryForObject("SELECT v FROM emoji_check", String.class);
			assertThat(saved).isEqualTo("🎉");
		} finally {
			jdbcTemplate.execute("DROP TABLE emoji_check");
		}
	}

	@Test
	void Flyway_첫_마이그레이션이_MySQL에_적용된다() {
		Map<String, Object> first = jdbcTemplate
			.queryForMap("SELECT script, success FROM flyway_schema_history WHERE version = '1'");
		Map<String, Object> database = jdbcTemplate.queryForMap("""
				SELECT default_character_set_name AS charset, default_collation_name AS collation
				FROM information_schema.schemata WHERE schema_name = DATABASE()
				""");

		assertThat(first.get("script")).isEqualTo("V1__database_charset.sql");
		assertThat(first.get("success")).isEqualTo(true);
		assertThat(database.get("charset")).isEqualTo("utf8mb4");
		assertThat(database.get("collation")).isEqualTo("utf8mb4_0900_ai_ci");
	}

	@Test
	void Redis에_값을_쓰고_읽는다() {
		redisTemplate.opsForValue().set("stack-check", "ok");

		assertThat(redisTemplate.opsForValue().get("stack-check")).isEqualTo("ok");
	}

	@Test
	void AWS_SDK_v2로_MinIO에_파일을_올리고_읽는다() {
		try (S3Client s3 = S3Client.builder()
			.endpointOverride(URI.create(minio.getS3URL()))
			.region(Region.US_EAST_1)
			.credentialsProvider(StaticCredentialsProvider
				.create(AwsBasicCredentials.create(minio.getUserName(), minio.getPassword())))
			.forcePathStyle(true)
			.build()) {
			s3.createBucket(b -> b.bucket("stack-check"));
			s3.putObject(b -> b.bucket("stack-check").key("hello.txt"), RequestBody.fromString("hello"));

			String body = s3.getObjectAsBytes(b -> b.bucket("stack-check").key("hello.txt")).asUtf8String();

			assertThat(body).isEqualTo("hello");
		}
	}

	@Test
	void Gotenberg가_HTML을_PDF로_만든다() {
		String baseUrl = "http://" + gotenberg.getHost() + ":"
				+ gotenberg.getMappedPort(TestcontainersConfiguration.GOTENBERG_PORT);
		var form = new LinkedMultiValueMap<String, Object>();
		form.add("files", new ByteArrayResource("<h1>안녕하세요</h1>".getBytes(StandardCharsets.UTF_8)) {
			@Override
			public String getFilename() {
				return "index.html";
			}
		});

		byte[] pdf = RestClient.create(baseUrl)
			.post()
			.uri("/forms/chromium/convert/html")
			.contentType(MediaType.MULTIPART_FORM_DATA)
			.body(form)
			.retrieve()
			.body(byte[].class);

		assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
	}

	@Test
	void 손실_WebP를_품질을_지정해_인코딩한다() throws IOException {
		BufferedImage image = new BufferedImage(64, 36, BufferedImage.TYPE_INT_RGB);

		byte[] webp = ImmutableImage.fromAwt(image).bytes(WebpWriter.DEFAULT.withQ(80));

		assertThat(new String(webp, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
		assertThat(new String(webp, 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
	}

}
