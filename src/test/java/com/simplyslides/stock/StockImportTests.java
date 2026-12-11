package com.simplyslides.stock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.FakePixabay;
import com.simplyslides.support.FakePixabay.Reply;
import com.simplyslides.support.FakePixabayConfiguration;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.StockApi;
import com.simplyslides.support.TestImages;

import software.amazon.awssdk.services.s3.S3Client;

/**
 * Issue #12 완료 조건: 무료 소재 가져오기 (docs/acceptance.md 4절 "가져오기").
 * 가짜 Pixabay가 API와 이미지 서버 역할을 함께 한다. 내려받은 뒤의 처리는 실제 코드와 실제 MySQL·Redis·MinIO를 거친다.
 * 시간 상한만 줄였다(API 3초 → 1초, 내려받기 10초 → 1초). 크기 상한(20MB)과 리다이렉트 수(3)는 운영 값 그대로다.
 * 테스트마다 다른 사진 ID를 쓴다(사진 조회 캐시가 섞이지 않는다).
 */
@Import({ TestcontainersConfiguration.class, FakePixabayConfiguration.class })
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class StockImportTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	FakePixabay pixabay;

	@Autowired
	StringRedisTemplate redis;

	@Autowired
	S3Client s3;

	DeckApi api;

	ImageApi images;

	StockApi stock;

	TestDeck deck;

	@BeforeEach
	void setUp() throws Exception {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
		stock = new StockApi(mockMvc);
		deck = api.createDeck();
		pixabay.reset();
		redis.delete(StockCache.PAUSED_KEY);
		// 무료 API가 주는 가장 큰 사진과 같은 크기(긴 변 1280).
		pixabay.serveImage(TestImages.jpeg(1280, 710));
	}

	@Test
	void 사진_ID로_가져오면_202이고_서버가_내려받아_READY가_되며_출처와_작가_정보가_저장된다() throws Exception {
		long photoId = StockApi.newPhotoId();

		long imageId = StockApi.imageId(stock.importPhoto(deck, photoId)
			.andExpect(status().isAccepted())
			.andExpect(jsonPath("$.status").value("PROCESSING"))
			.andExpect(jsonPath("$.source").value("PIXABAY"))
			.andExpect(jsonPath("$.authorName").value("blizniak")));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<String>read(image, "$.source")).isEqualTo("PIXABAY");
		assertThat(JsonPath.<String>read(image, "$.authorName")).isEqualTo("blizniak");
		assertThat(JsonPath.<String>read(image, "$.authorUrl")).isEqualTo("https://pixabay.com/users/817/");
		assertThat(JsonPath.<String>read(image, "$.sourceUrl"))
			.isEqualTo("https://pixabay.com/photos/flower-rose-garden-yellow-rose-113735/");
		assertThat(jdbcTemplate.queryForMap("SELECT source, author_name, author_url, source_url FROM deck_image WHERE id = ?", imageId))
			.containsEntry("source", "PIXABAY")
			.containsEntry("author_name", "blizniak")
			.containsEntry("author_url", "https://pixabay.com/users/817/")
			.containsEntry("source_url", "https://pixabay.com/photos/flower-rose-garden-yellow-rose-113735/");
		// Pixabay 사진 조회 1번, 이미지 서버에서 내려받기 1번.
		assertThat(pixabay.photoCalls()).hasSize(1);
		assertThat(pixabay.photoCalls().getFirst()).containsEntry("id", Long.toString(photoId))
			.containsEntry("key", FakePixabay.API_KEY);
		assertThat(pixabay.downloads()).containsExactly("/get/" + photoId + "_1280.jpg");
	}

	@Test
	void 가져온_사진은_업로드와_같은_처리를_거친다_원본이_1280이라_1920_크기는_만들어지지_않는다() throws Exception {
		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<Integer>read(image, "$.width")).isEqualTo(1280);
		assertThat(JsonPath.<Integer>read(image, "$.height")).isEqualTo(710);
		assertThat(JsonPath.<String>read(image, "$.dominantColor")).startsWith("#");
		List<Integer> widths = JsonPath.read(image, "$.variants[*].width");
		assertThat(widths).isNotEmpty().allMatch(width -> width <= 1280).doesNotContain(1920);
		// 원본을 비공개 버킷에 보관하고, 내려받아 둔 임시 파일은 지운다(업로드와 같다).
		String originalKey = jdbcTemplate.queryForObject(
				"SELECT f.original_key FROM image_file f JOIN deck_image d ON d.image_file_id = f.id WHERE d.id = ?",
				String.class, imageId);
		assertThat(s3.headObject(head -> head.bucket(TestcontainersConfiguration.PRIVATE_BUCKET).key(originalKey)).contentLength())
			.isPositive();
		assertThat(s3.listObjectsV2(list -> list.bucket(TestcontainersConfiguration.PRIVATE_BUCKET).prefix("uploads/" + imageId))
			.contents()).isEmpty();
	}

	@Test
	void 가져온_사진의_출처와_작가_정보는_덱_조회와_공유_조회_응답에도_있다() throws Exception {
		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		images.awaitDone(deck, imageId);
		api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(imageId));

		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.images[0].source").value("PIXABAY"))
			.andExpect(jsonPath("$.images[0].authorName").value("blizniak"))
			.andExpect(jsonPath("$.images[0].authorUrl").value("https://pixabay.com/users/817/"))
			.andExpect(jsonPath("$.images[0].sourceUrl").exists());
		mockMvc.perform(get("/api/p/{shareToken}", deck.shareToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.images[0].source").value("PIXABAY"))
			.andExpect(jsonPath("$.images[0].authorName").value("blizniak"))
			.andExpect(jsonPath("$.images[0].authorUrl").value("https://pixabay.com/users/817/"));
	}

	@Test
	void 작가_정보는_서버가_Pixabay에서_받은_값이다_요청에_다른_값을_넣어도_무시된다() throws Exception {
		long photoId = StockApi.newPhotoId();
		String body = """
				{"photoId": %d, "authorName": "가짜 작가", "authorUrl": "https://evil.example/", "sourceUrl": "https://evil.example/p",
				 "downloadUrl": "https://evil.example/x.jpg", "url": "https://evil.example/x.jpg", "source": "UPLOAD"}
				""".formatted(photoId);

		String accepted = mockMvc
			.perform(post("/api/deck/images/pixabay").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isAccepted())
			.andReturn()
			.getResponse()
			.getContentAsString();
		String image = images.awaitDone(deck, ((Number) JsonPath.read(accepted, "$.id")).longValue());

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<String>read(image, "$.source")).isEqualTo("PIXABAY");
		assertThat(JsonPath.<String>read(image, "$.authorName")).isEqualTo("blizniak");
		assertThat(JsonPath.<String>read(image, "$.authorUrl")).isEqualTo("https://pixabay.com/users/817/");
		// 서버가 연 주소는 Pixabay가 준 것 하나뿐이다.
		assertThat(pixabay.downloads()).containsExactly("/get/" + photoId + "_1280.jpg");
	}

	@Test
	void 사진_ID가_없거나_숫자가_아니면_400이고_Pixabay_호출은_0번이다() throws Exception {
		for (String body : new String[] { "{}", "{\"photoId\": null}", "{\"photoId\": 0}", "{\"photoId\": -5}",
				"{\"photoId\": \"abc\"}" }) {
			mockMvc
				.perform(post("/api/deck/images/pixabay").header(HttpHeaders.AUTHORIZATION, deck.bearer())
					.contentType(MediaType.APPLICATION_JSON)
					.content(body))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		}

		assertThat(pixabay.apiCalls()).isEmpty();
		assertThat(api.count("deck_image", deck.id())).isZero();
	}

	@Test
	void 같은_사진_ID를_24시간_안에_다시_가져오면_Pixabay_사진_조회_호출은_1번이다() throws Exception {
		long photoId = StockApi.newPhotoId();
		TestDeck otherDeck = api.createDeck();

		long first = StockApi.imageId(stock.importPhoto(deck, photoId).andExpect(status().isAccepted()));
		long second = StockApi.imageId(stock.importPhoto(otherDeck, photoId).andExpect(status().isAccepted()));

		assertThat(JsonPath.<String>read(images.awaitDone(deck, first), "$.status")).isEqualTo("READY");
		assertThat(JsonPath.<String>read(images.awaitDone(otherDeck, second), "$.authorName")).isEqualTo("blizniak");
		assertThat(pixabay.photoCalls()).hasSize(1);
		assertThat(redis.getExpire(StockCache.photoKey(photoId), java.util.concurrent.TimeUnit.MINUTES))
			.isBetween(24 * 60L - 1, 24 * 60L);
		assertThat(redis.opsForValue().get(StockCache.photoKey(photoId))).doesNotContain(FakePixabay.API_KEY);
	}

	@Test
	void 검색_결과에_있던_사진을_가져오면_Pixabay_사진_조회_호출은_0번이다() throws Exception {
		// 검색 결과(견본)의 첫 사진이 113735다.
		mockMvc.perform(get("/api/stock-photos").param("query", "flower " + UUID.randomUUID())
			.header(HttpHeaders.AUTHORIZATION, deck.bearer())).andExpect(status().isOk());
		assertThat(pixabay.searchCalls()).hasSize(1);

		long imageId = StockApi.imageId(stock.importPhoto(deck, 113735).andExpect(status().isAccepted()));

		assertThat(JsonPath.<String>read(images.awaitDone(deck, imageId), "$.status")).isEqualTo("READY");
		assertThat(pixabay.photoCalls()).isEmpty();
		assertThat(pixabay.downloads()).hasSize(1);
	}

	@Test
	void 없는_사진_ID면_404_NOT_FOUND이고_덱_이미지가_생기지_않는다() throws Exception {
		// 실제 Pixabay가 없는 ID에 준 응답(400과 글자 한 줄)
		pixabay.apiReplies(Reply.error(400, FakePixabay.fixture("photo-not-found.txt")));

		stock.importPhoto(deck, StockApi.newPhotoId())
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));

		assertThat(api.count("deck_image", deck.id())).isZero();
		assertThat(pixabay.downloads()).isEmpty();
	}

	@Test
	void 사진_조회에서_Pixabay가_시간_안에_응답하지_않거나_500을_주면_503_STOCK_UNAVAILABLE과_Retry_After이고_덱_이미지가_생기지_않는다()
			throws Exception {
		pixabay.apiReplies(Reply.json(pixabay.photoJson(1, pixabay.imageUrl(1))).after(FakePixabayConfiguration.TOO_SLOW));
		stock.importPhoto(deck, StockApi.newPhotoId())
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("STOCK_UNAVAILABLE"))
			.andExpect(header().string(HttpHeaders.RETRY_AFTER, "10"));

		pixabay.apiReplies(Reply.error(500, "Internal Server Error"));
		stock.importPhoto(deck, StockApi.newPhotoId())
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("STOCK_UNAVAILABLE"))
			.andExpect(header().string(HttpHeaders.RETRY_AFTER, "10"));

		// 틀린 키(400)는 "없는 사진"이 아니다.
		pixabay.apiReplies(Reply.error(400, FakePixabay.fixture("invalid-key.txt")));
		stock.importPhoto(deck, StockApi.newPhotoId())
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("STOCK_UNAVAILABLE"));

		assertThat(api.count("deck_image", deck.id())).isZero();
		assertThat(pixabay.downloads()).isEmpty();
	}

	@Test
	void 사진_조회에서_Pixabay가_429를_주면_503이고_Retry_After는_Pixabay가_알려_준_시간이며_그동안은_부르지_않는다() throws Exception {
		pixabay.apiReplies(Reply.error(429, "[ERROR 429] API rate limit exceeded").withHeader("X-RateLimit-Reset", "42"));

		stock.importPhoto(deck, StockApi.newPhotoId())
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("STOCK_UNAVAILABLE"))
			.andExpect(header().string(HttpHeaders.RETRY_AFTER, "42"));
		stock.importPhoto(deck, StockApi.newPhotoId())
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("STOCK_UNAVAILABLE"))
			.andExpect(header().exists(HttpHeaders.RETRY_AFTER));

		assertThat(pixabay.apiCalls()).hasSize(1);
		assertThat(api.count("deck_image", deck.id())).isZero();
	}

	@Test
	void Pixabay가_준_사진_주소의_호스트가_허용_목록에_없으면_내려받지_않고_FAILED_DOWNLOAD_FAILED다() throws Exception {
		long photoId = StockApi.newPhotoId();
		// 같은 가짜 서버를 다른 호스트 이름(127.0.0.1)으로 가리킨다. 열면 열리는 주소지만 허용 목록(localhost)에 없다.
		pixabay.apiReplies(Reply.json(pixabay.photoJson(photoId, pixabay.otherHostOrigin() + "/get/x_1280.jpg")));

		long imageId = StockApi.imageId(stock.importPhoto(deck, photoId).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("DOWNLOAD_FAILED");
		assertThat(pixabay.downloads()).isEmpty();
	}

	@Test
	void 리다이렉트로_다른_호스트로_가면_따라가지_않고_FAILED_DOWNLOAD_FAILED다() throws Exception {
		pixabay.imageServerReplies(path -> Reply.redirect(pixabay.otherHostOrigin() + "/get/elsewhere.jpg"));

		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("DOWNLOAD_FAILED");
		// 처음 주소만 열었고, 옮겨 가라는 주소는 열지 않았다.
		assertThat(pixabay.downloads()).hasSize(1).doesNotContain("/get/elsewhere.jpg");
	}

	@Test
	void 허용_목록_안의_리다이렉트는_세_번까지_따라간다() throws Exception {
		byte[] jpeg = TestImages.jpeg(640, 480);
		pixabay.imageServerReplies(path -> switch (path) {
			case "/get/hop1" -> Reply.redirect(pixabay.origin() + "/get/hop2");
			// 상대 주소도 지금 주소를 기준으로 풀어서 검사한다.
			case "/get/hop2" -> Reply.redirect("/get/hop3");
			case "/get/hop3" -> Reply.image(jpeg);
			default -> Reply.redirect("/get/hop1");
		});

		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));

		assertThat(JsonPath.<String>read(images.awaitDone(deck, imageId), "$.status")).isEqualTo("READY");
		assertThat(pixabay.downloads()).hasSize(4).endsWith("/get/hop1", "/get/hop2", "/get/hop3");
	}

	@Test
	void 리다이렉트가_세_번을_넘으면_FAILED_DOWNLOAD_FAILED다() throws Exception {
		// 끝없이 옮겨 가라고 하는 서버
		pixabay.imageServerReplies(path -> Reply.redirect("/get/again-" + UUID.randomUUID()));

		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("DOWNLOAD_FAILED");
		// 처음 요청 1번 + 리다이렉트 3번
		assertThat(pixabay.downloads()).hasSize(4);
	}

	@Test
	void 내려받은_파일이_20MB를_넘으면_FAILED_DOWNLOAD_FAILED다() throws Exception {
		pixabay.serveImage(new byte[20 * 1024 * 1024 + 1]);

		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("DOWNLOAD_FAILED");
	}

	@Test
	void 내려받기가_시간_상한을_넘으면_FAILED_DOWNLOAD_FAILED다() throws Exception {
		pixabay.imageServerReplies(path -> Reply.image(TestImages.jpeg(64, 48)).after(FakePixabayConfiguration.TOO_SLOW));

		long begin = System.nanoTime();
		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		// 요청은 내려받기를 기다리지 않고 바로 끝난다(내려받기는 처리 스레드의 일이다).
		assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofMillis(800));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("DOWNLOAD_FAILED");
		// 가짜 서버의 지연(3초)을 다 기다리지 않고 상한(테스트에서는 1초)에서 끊었다.
		assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofMillis(2500));
	}

	@Test
	void 이미지_서버가_5xx를_주면_FAILED_DOWNLOAD_FAILED이고_사진_조회_캐시는_그대로다() throws Exception {
		long photoId = StockApi.newPhotoId();
		pixabay.imageServerReplies(path -> Reply.error(503, "Service Unavailable"));

		long imageId = StockApi.imageId(stock.importPhoto(deck, photoId).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("DOWNLOAD_FAILED");
		assertThat(redis.hasKey(StockCache.photoKey(photoId))).isTrue();
	}

	@Test
	void 내려받기가_4xx로_실패하면_그_사진의_조회_캐시가_지워져서_다시_가져올_때_새_주소를_받는다() throws Exception {
		long photoId = StockApi.newPhotoId();
		// 캐시에 든 주소가 죽은 상황: 처음 받은 주소는 404, 새로 받은 주소는 살아 있다.
		pixabay.apiReplies(Reply.json(pixabay.photoJson(photoId, pixabay.origin() + "/get/expired.jpg")));
		byte[] jpeg = TestImages.jpeg(640, 480);
		pixabay.imageServerReplies(path -> path.equals("/get/expired.jpg") ? Reply.error(404, "Not Found") : Reply.image(jpeg));

		long failedId = StockApi.imageId(stock.importPhoto(deck, photoId).andExpect(status().isAccepted()));
		String failed = images.awaitDone(deck, failedId);
		assertThat(JsonPath.<String>read(failed, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(failed, "$.failureReason")).isEqualTo("DOWNLOAD_FAILED");
		assertThat(redis.hasKey(StockCache.photoKey(photoId))).isFalse();

		pixabay.apiReplies(pixabay::real);
		long retriedId = StockApi.imageId(stock.importPhoto(deck, photoId).andExpect(status().isAccepted()));

		assertThat(JsonPath.<String>read(images.awaitDone(deck, retriedId), "$.status")).isEqualTo("READY");
		assertThat(pixabay.photoCalls()).hasSize(2);
	}

	@Test
	void 내려받은_것이_이미지가_아니면_FAILED_UNSUPPORTED_FORMAT이다() throws Exception {
		pixabay.imageServerReplies(path -> new Reply(200, "text/html", "<html>blocked</html>".getBytes(), java.util.Map.of(),
				Duration.ZERO));

		long imageId = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		String image = images.awaitDone(deck, imageId);

		assertThat(JsonPath.<String>read(image, "$.status")).isEqualTo("FAILED");
		assertThat(JsonPath.<String>read(image, "$.failureReason")).isEqualTo("UNSUPPORTED_FORMAT");
	}

	@Test
	void 덱_이미지가_300장이면_가져오기는_400_DECK_LIMIT_EXCEEDED이고_Pixabay_호출은_0번이다() throws Exception {
		jdbcTemplate.batchUpdate("""
				INSERT INTO deck_image (deck_id, source, status, status_changed_at, created_at)
				VALUES (?, 'UPLOAD', 'UPLOADING', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
				""", java.util.Collections.nCopies(300, new Object[] { deck.id() }));

		stock.importPhoto(deck, StockApi.newPhotoId())
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("DECK_LIMIT_EXCEEDED"));

		assertThat(pixabay.apiCalls()).isEmpty();
		assertThat(api.count("deck_image", deck.id())).isEqualTo(300);
	}

	@Test
	void 편집_토큰_없이_가져오면_401이고_Pixabay_호출은_0번이다() throws Exception {
		mockMvc.perform(post("/api/deck/images/pixabay").contentType(MediaType.APPLICATION_JSON).content("{\"photoId\": 1}"))
			.andExpect(status().isUnauthorized());

		assertThat(pixabay.apiCalls()).isEmpty();
	}

	@Test
	void 가져오기의_응답과_서버_로그_어디에도_Pixabay_API_키가_없다(CapturedOutput output) throws Exception {
		long ok = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		String done = images.awaitDone(deck, ok);
		pixabay.imageServerReplies(path -> Reply.error(404, "Not Found"));
		long failed = StockApi.imageId(stock.importPhoto(deck, StockApi.newPhotoId()).andExpect(status().isAccepted()));
		String failure = images.awaitDone(deck, failed);
		pixabay.apiReplies(Reply.error(500, "boom"));
		String unavailable = stock.importPhoto(deck, StockApi.newPhotoId())
			.andExpect(status().isServiceUnavailable())
			.andReturn()
			.getResponse()
			.getContentAsString();

		assertThat(done + failure + unavailable + images.list(deck)).doesNotContain(FakePixabay.API_KEY);
		assertThat(output.getAll()).contains("DOWNLOAD_FAILED").doesNotContain(FakePixabay.API_KEY);
	}

}
