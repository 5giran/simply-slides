package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.TestImages;
import com.sksamuel.scrimage.ImmutableImage;
import com.sksamuel.scrimage.webp.WebpWriter;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * Issue #9 완료 조건: 이미지 처리 (docs/acceptance.md 3절 "처리", "전달").
 * 화면과 같은 순서로 실제 MinIO에 올리고, 만들어진 WebP는 공개 주소로 내려받아 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ImageProcessingTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	S3Client s3;

	@Autowired
	ImageProcessingQueue queue;

	DeckApi api;

	ImageApi images;

	final HttpClient http = HttpClient.newHttpClient();

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
	}

	@Test
	void JPEG_4000x3000을_처리하면_READY가_되고_WebP_세_개와_대표_색과_원본_가로세로가_생긴다() throws Exception {
		TestDeck deck = api.createDeck();

		String image = images.process(deck, TestImages.jpeg(4000, 3000), "image/jpeg");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<Integer>read(image, "$.width")).isEqualTo(4000);
		assertThat(JsonPath.<Integer>read(image, "$.height")).isEqualTo(3000);
		assertThat(JsonPath.<String>read(image, "$.dominantColor")).matches("#[0-9a-f]{6}");
		assertThat(JsonPath.<List<Integer>>read(image, "$.variants[*].width")).containsExactly(480, 1080, 1920);
		for (String url : JsonPath.<List<String>>read(image, "$.variants[*].url")) {
			assertThat(fetch(url).statusCode()).isEqualTo(200);
		}
	}

	@Test
	void PNG_1000x800을_처리하면_480_WebP만_생기고_1080과_1920은_만들지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		byte[] file = TestImages.png(1000, 800);

		String image = images.process(deck, file, "image/png");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<List<Integer>>read(image, "$.variants[*].width")).containsExactly(480);
		String hash = ImageProcessor.sha256Hex(file);
		assertThat(publicObjectExists(hash + "/480.webp")).isTrue();
		assertThat(publicObjectExists(hash + "/1080.webp")).isFalse();
		assertThat(publicObjectExists(hash + "/1920.webp")).isFalse();
	}

	@Test
	void 생성된_파일은_실제로_WebP_형식이고_크기별_가로_길이가_정확하다() throws Exception {
		TestDeck deck = api.createDeck();

		String image = images.process(deck, TestImages.jpeg(4000, 3000), "image/jpeg");

		List<Integer> widths = JsonPath.read(image, "$.variants[*].width");
		List<String> urls = JsonPath.read(image, "$.variants[*].url");
		for (int i = 0; i < widths.size(); i++) {
			byte[] webp = fetch(urls.get(i)).body();
			assertThat(new String(webp, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
			assertThat(new String(webp, 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
			ImmutableImage decoded = ImmutableImage.loader().fromBytes(webp);
			assertThat(decoded.width).isEqualTo(widths.get(i));
			// 비율(4:3)을 지킨다.
			assertThat(decoded.height).isEqualTo(widths.get(i) * 3 / 4);
		}
	}

	// 가장 작은 크기(480)보다 작은 원본은 원본 크기 하나만 만든다(키우지 않는다).
	@Test
	void 가로_480보다_작은_이미지는_원본_크기_하나만_만든다() throws Exception {
		TestDeck deck = api.createDeck();

		String image = images.process(deck, TestImages.png(300, 200), "image/png");

		assertThat(JsonPath.<List<Integer>>read(image, "$.variants[*].width")).containsExactly(300);
		byte[] webp = fetch(JsonPath.read(image, "$.variants[0].url")).body();
		assertThat(ImmutableImage.loader().fromBytes(webp).width).isEqualTo(300);
	}

	@Test
	void WebP로_올린_이미지도_같은_처리를_거친다() throws Exception {
		TestDeck deck = api.createDeck();
		byte[] webp = ImmutableImage.loader().fromBytes(TestImages.png(1200, 900)).bytes(WebpWriter.DEFAULT.withQ(90));

		String image = images.process(deck, webp, "image/webp");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<Integer>read(image, "$.width")).isEqualTo(1200);
		assertThat(JsonPath.<List<Integer>>read(image, "$.variants[*].width")).containsExactly(480, 1080);
	}

	// 파일은 수십 KB인데 헤더에 4억 픽셀이라고 적혀 있다(압축 폭탄). 풀어 보지 않고 헤더만 보고 거부한다.
	@Test
	void PNG_20000x20000은_디코딩_전에_거부되고_FAILED이고_이유가_PIXEL_LIMIT_EXCEEDED다() throws Exception {
		TestDeck deck = api.createDeck();
		byte[] bomb = TestImages.hugePng(20000, 20000);
		assertThat(bomb.length).isLessThan(1024 * 1024);

		String image = images.process(deck, bomb, "image/png");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("PIXEL_LIMIT_EXCEEDED");
		// 파일 행도, 크기별 파일도 만들지 않았다.
		assertThat(publicObjectExists(ImageProcessor.sha256Hex(bomb) + "/480.webp")).isFalse();
	}

	// 상한(5,000만 픽셀) 바로 아래는 받는다. 고화소 휴대폰 원본(약 48MP)이 여기에 든다.
	@Test
	void 픽셀_수_상한_아래인_큰_이미지는_처리한다() throws Exception {
		TestDeck deck = api.createDeck();

		String image = images.process(deck, TestImages.hugePng(7000, 7000), "image/png");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<Integer>read(image, "$.width")).isEqualTo(7000);
		assertThat(JsonPath.<List<Integer>>read(image, "$.variants[*].width")).containsExactly(480, 1080, 1920);
	}

	@Test
	void 확장자는_jpg인데_내용이_PDF인_파일은_FAILED이고_이유가_UNSUPPORTED_FORMAT이다() throws Exception {
		TestDeck deck = api.createDeck();
		byte[] pdf = "%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n<< >>\n%%EOF\n"
			.getBytes(StandardCharsets.US_ASCII);

		// 화면이 photo.jpg라는 이름을 보고 image/jpeg로 올린 경우다.
		String image = images.process(deck, pdf, "image/jpeg");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("UNSUPPORTED_FORMAT");
		assertThat(JsonPath.<List<Object>>read(image, "$[?(@.variants)]")).isEmpty();
	}

	@Test
	void 깨진_JPEG은_FAILED이고_이유가_DECODE_FAILED다() throws Exception {
		TestDeck deck = api.createDeck();
		// 앞부분(JPEG 표시와 헤더 일부)만 남기고 잘린 파일
		byte[] broken = Arrays.copyOf(TestImages.jpeg(800, 600), 300);

		String image = images.process(deck, broken, "image/jpeg");

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("DECODE_FAILED");
	}

	@Test
	void 원본_파일은_처리_후에도_스토리지에_남아_있다() throws Exception {
		TestDeck deck = api.createDeck();
		byte[] file = TestImages.jpeg(800, 600);
		long imageId = images.upload(deck, file, "image/jpeg");
		images.complete(deck, imageId);

		images.awaitDone(deck, imageId);

		String originalKey = jdbcTemplate.queryForObject("""
				SELECT f.original_key FROM image_file f JOIN deck_image i ON i.image_file_id = f.id WHERE i.id = ?
				""", String.class, imageId);
		assertThat(originalKey).isEqualTo("originals/" + ImageProcessor.sha256Hex(file));
		byte[] kept = s3
			.getObjectAsBytes(request -> request.bucket(TestcontainersConfiguration.PRIVATE_BUCKET).key(originalKey))
			.asByteArray();
		assertThat(kept).isEqualTo(file);
		// 브라우저가 올린 임시 파일은 지운다.
		assertThatThrownBy(() -> s3
			.headObject(request -> request.bucket(TestcontainersConfiguration.PRIVATE_BUCKET).key("uploads/" + imageId)))
			.isInstanceOf(NoSuchKeyException.class);
	}

	@Test
	void 크기별_WebP의_파일_이름에_내용_해시가_들어_있고_Cache_Control이_immutable이다() throws Exception {
		TestDeck deck = api.createDeck();
		byte[] file = TestImages.jpeg(1600, 900);

		String image = images.process(deck, file, "image/jpeg");

		String hash = ImageProcessor.sha256Hex(file);
		List<String> urls = JsonPath.read(image, "$.variants[*].url");
		assertThat(urls).hasSize(2);
		for (String url : urls) {
			assertThat(url).contains("/" + hash + "/");
			HttpResponse<byte[]> response = fetch(url);
			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.headers().firstValue(HttpHeaders.CACHE_CONTROL))
				.hasValue("public, max-age=31536000, immutable");
			assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE)).hasValue("image/webp");
		}
	}

	// 처리가 끝나도 덱 버전은 그대로다(편집 중 저장이 412가 되지 않는다). 공유 화면의 ETag만 바뀐다.
	@Test
	void 처리가_끝나면_덱_버전은_그대로이고_공유_조회의_ETag는_바뀐다() throws Exception {
		TestDeck deck = api.createDeck();
		long imageId = images.upload(deck, TestImages.jpeg(800, 600), "image/jpeg");
		api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(imageId));
		long versionBefore = api.version(deck);
		String etagBefore = shareEtag(deck);

		images.complete(deck, imageId);
		images.awaitDone(deck, imageId);

		assertThat(api.version(deck)).isEqualTo(versionBefore);
		assertThat(shareEtag(deck)).isNotEqualTo(etagBefore);
	}

	// 대기열이 메모리에 있어서 재시작하면 처리 중이던 작업이 사라진다. 그 이미지를 화면이 끝없이 기다리지 않게 한다.
	@Test
	void 서버가_시작할_때_PROCESSING으로_남은_이미지는_FAILED가_된다() throws Exception {
		TestDeck deck = api.createDeck();
		long interrupted = api.insertDeckImage(deck.id(), null, "PROCESSING");
		long uploading = api.insertDeckImage(deck.id(), null, "UPLOADING");
		long ready = api.insertReadyImage(deck.id(), 800, 600);

		queue.failInterrupted();

		assertThat(JsonPath.<String>read(images.image(deck, interrupted), "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(images.image(deck, interrupted), "$.failureReason"))
			.isEqualTo("PROCESSING_TIMEOUT");
		assertThat(JsonPath.<String>read(images.image(deck, uploading), "$.status")).isEqualTo("UPLOADING");
		assertThat(JsonPath.<String>read(images.image(deck, ready), "$.status")).isEqualTo("READY");
	}

	private HttpResponse<byte[]> fetch(String url) throws Exception {
		return http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofByteArray());
	}

	private boolean publicObjectExists(String key) {
		try {
			s3.headObject(request -> request.bucket(TestcontainersConfiguration.PUBLIC_BUCKET).key(key));
			return true;
		}
		catch (NoSuchKeyException e) {
			return false;
		}
	}

	private String shareEtag(TestDeck deck) throws Exception {
		return mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
	}

}
