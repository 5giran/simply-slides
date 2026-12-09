package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.ImageApi.Upload;
import com.simplyslides.support.TestImages;

import software.amazon.awssdk.services.s3.S3Client;

/**
 * Issue #8 완료 조건: 이미지 업로드 (docs/acceptance.md 3절 "업로드").
 * 파일은 presigned URL로 실제 MinIO에 올린다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ImageUploadApiTests {

	static final long MB = 1024 * 1024;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	S3Client s3;

	DeckApi api;

	ImageApi images;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
	}

	@Test
	void 업로드_URL을_요청하면_201과_함께_덱_이미지가_UPLOADING으로_생기고_받은_URL로_PUT하면_성공한다() throws Exception {
		TestDeck deck = api.createDeck();
		byte[] file = TestImages.jpeg(640, 480);

		String body = requestUpload(deck, "image/jpeg", file.length).andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		long imageId = ((Number) JsonPath.read(body, "$.id")).longValue();
		String uploadUrl = JsonPath.read(body, "$.uploadUrl");

		assertThat(jdbcTemplate.queryForObject("SELECT status FROM deck_image WHERE id = ? AND deck_id = ?",
				String.class, imageId, deck.id()))
			.isEqualTo("UPLOADING");
		// 만료 시각은 5분 뒤다.
		Instant expiresAt = Instant.parse(JsonPath.read(body, "$.expiresAt"));
		assertThat(expiresAt).isBetween(Instant.now().plusSeconds(240), Instant.now().plusSeconds(301));

		assertThat(images.put(uploadUrl, "image/jpeg", file)).isEqualTo(200);
		// 파일은 비공개 버킷에 그대로 올라가 있다.
		byte[] stored = s3
			.getObjectAsBytes(request -> request.bucket(TestcontainersConfiguration.PRIVATE_BUCKET)
				.key("uploads/" + imageId))
			.asByteArray();
		assertThat(stored).isEqualTo(file);
	}

	// 발급할 때 검사한 형식과 크기가 서명에 들어 있다. 다른 형식이나 더 큰 파일은 저장소가 받지 않는다.
	@Test
	void 발급받은_것과_다른_형식이나_크기로는_올릴_수_없다() throws Exception {
		TestDeck deck = api.createDeck();
		byte[] file = TestImages.jpeg(640, 480);
		Upload upload = images.requestUpload(deck, "image/jpeg", file.length);

		assertThat(images.put(upload.uploadUrl(), "image/png", file)).isEqualTo(403);
		assertThat(images.put(upload.uploadUrl(), "image/jpeg", new byte[file.length + 1])).isEqualTo(403);
	}

	@Test
	void 크기_21MB로_업로드_URL을_요청하면_400_FILE_TOO_LARGE다() throws Exception {
		TestDeck deck = api.createDeck();

		requestUpload(deck, "image/jpeg", 21 * MB).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"));
		// 상한(20MB)까지는 받는다.
		requestUpload(deck, "image/jpeg", 20 * MB).andExpect(status().isCreated());
		// 거절한 요청은 행을 남기지 않는다.
		assertThat(api.count("deck_image", deck.id())).isEqualTo(1);
	}

	@Test
	void 형식_image_gif로_업로드_URL을_요청하면_415_UNSUPPORTED_MEDIA_TYPE이다() throws Exception {
		TestDeck deck = api.createDeck();

		requestUpload(deck, "image/gif", MB).andExpect(status().isUnsupportedMediaType())
			.andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
		requestUpload(deck, "image/png", MB).andExpect(status().isCreated());
		requestUpload(deck, "image/webp", MB).andExpect(status().isCreated());
	}

	@Test
	void 덱의_이미지가_300장일_때_업로드_URL을_요청하면_400_DECK_LIMIT_EXCEEDED다() throws Exception {
		TestDeck deck = api.createDeck();
		for (int i = 0; i < 299; i++) {
			api.insertDeckImage(deck.id(), null, "READY");
		}

		requestUpload(deck, "image/jpeg", MB).andExpect(status().isCreated());
		requestUpload(deck, "image/jpeg", MB).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("DECK_LIMIT_EXCEEDED"));
	}

	@Test
	void 스토리지에_파일을_올리지_않고_완료_알림을_보내면_409_UPLOAD_NOT_FOUND다() throws Exception {
		TestDeck deck = api.createDeck();
		Upload upload = images.requestUpload(deck, "image/jpeg", MB);

		complete(deck, upload.id()).andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("UPLOAD_NOT_FOUND"));
		// 상태는 그대로라서, 파일을 올린 뒤 다시 알릴 수 있다.
		assertThat(statusOf(upload.id())).isEqualTo("UPLOADING");
	}

	@Test
	void 완료_알림을_보내면_202이고_상태가_PROCESSING이_된다() throws Exception {
		TestDeck deck = api.createDeck();
		long imageId = images.upload(deck, TestImages.jpeg(640, 480), "image/jpeg");
		long versionBefore = api.version(deck);

		complete(deck, imageId).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.id").value(imageId))
			.andExpect(jsonPath("$.status").value("PROCESSING"));

		// 이미지 상태가 바뀌어도 덱 버전은 그대로다(편집 중 저장이 412가 되지 않는다).
		assertThat(api.version(deck)).isEqualTo(versionBefore);
	}

	@Test
	void 다른_덱의_이미지에는_완료_알림을_보낼_수_없다() throws Exception {
		TestDeck deck = api.createDeck();
		TestDeck other = api.createDeck();
		long imageId = images.upload(deck, TestImages.jpeg(640, 480), "image/jpeg");

		complete(other, imageId).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
		mockMvc.perform(get("/api/deck/images/" + imageId).header(HttpHeaders.AUTHORIZATION, other.bearer()))
			.andExpect(status().isNotFound());
		assertThat(statusOf(imageId)).isEqualTo("UPLOADING");
	}

	@Test
	void 편집_토큰_없이는_업로드_URL을_받을_수_없다() throws Exception {
		mockMvc
			.perform(post("/api/deck/images/uploads").contentType(MediaType.APPLICATION_JSON)
				.content("{\"contentType\": \"image/jpeg\", \"size\": 1000}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
	}

	@Test
	void 이_덱의_이미지_목록은_올린_순서대로_상태와_함께_나온다() throws Exception {
		TestDeck deck = api.createDeck();
		long ready = api.insertReadyImage(deck.id(), 1600, 900);
		Upload uploading = images.requestUpload(deck, "image/png", MB);
		api.insertReadyImage(api.createDeck().id(), 800, 600);

		mockMvc.perform(get("/api/deck/images").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.length()").value(2))
			.andExpect(jsonPath("$[0].id").value(ready))
			.andExpect(jsonPath("$[0].status").value("READY"))
			.andExpect(jsonPath("$[0].width").value(1600))
			.andExpect(jsonPath("$[0].variants.length()").value(2))
			.andExpect(jsonPath("$[1].id").value(uploading.id()))
			.andExpect(jsonPath("$[1].status").value("UPLOADING"));
	}

	private ResultActions requestUpload(TestDeck deck, String contentType, long size) throws Exception {
		return mockMvc.perform(post("/api/deck/images/uploads").header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"contentType\": \"%s\", \"size\": %d}".formatted(contentType, size)));
	}

	private ResultActions complete(TestDeck deck, long imageId) throws Exception {
		return mockMvc
			.perform(post("/api/deck/images/" + imageId + "/complete").header(HttpHeaders.AUTHORIZATION, deck.bearer()));
	}

	private String statusOf(long imageId) {
		return jdbcTemplate.queryForObject("SELECT status FROM deck_image WHERE id = ?", String.class, imageId);
	}

}
