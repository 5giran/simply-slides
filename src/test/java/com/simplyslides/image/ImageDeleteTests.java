package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.ImageApi;
import com.simplyslides.support.TestImages;

import software.amazon.awssdk.services.s3.S3Client;

/**
 * Issue #47 완료 조건: 덱 이미지 삭제 (docs/acceptance.md 3절 "삭제").
 * 처리 중인 순간을 붙잡아 두려고 변환기를 감싼다(spy).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ImageDeleteTests {

	static final long MB = 1024 * 1024;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	S3Client s3;

	@MockitoSpyBean
	ImageConverter converter;

	DeckApi api;

	ImageApi images;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
	}

	@Test
	void READY_이미지를_삭제하면_204이고_목록에서_사라지며_단건_조회는_404_NOT_FOUND다() throws Exception {
		TestDeck deck = api.createDeck();
		long kept = api.insertReadyImage(deck.id(), 1600, 900);
		long imageId = api.insertReadyImage(deck.id(), 800, 600);
		long versionBefore = api.version(deck);

		// 삭제도 덱을 바꾸는 요청이다. 새 덱 버전이 ETag로 온다.
		deleteImage(deck, api.ifMatch(deck), imageId).andExpect(status().isNoContent())
			.andExpect(header().string(HttpHeaders.ETAG, "\"" + (versionBefore + 1) + "\""));

		assertThat(JsonPath.<List<Integer>>read(images.list(deck), "$[*].id")).containsExactly((int) kept);
		getImage(deck, imageId).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
		// 편집 조회의 이미지 목록에서도 빠지고, 그 응답의 ETag가 삭제 응답의 ETag와 같다.
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(header().string(HttpHeaders.ETAG, "\"" + (versionBefore + 1) + "\""))
			.andExpect(jsonPath("$.images.length()").value(1))
			.andExpect(jsonPath("$.images[0].id").value(kept));
	}

	@Test
	void FAILED와_UPLOADING_이미지도_삭제할_수_있고_삭제한_만큼_덱당_이미지_수_상한에_자리가_난다() throws Exception {
		TestDeck deck = api.createDeck();
		for (int i = 0; i < 298; i++) {
			api.insertDeckImage(deck.id(), null, "READY");
		}
		long failed = api.insertDeckImage(deck.id(), null, "FAILED");
		long uploading = images.requestUpload(deck, "image/jpeg", MB).id();
		// 300장: 더 받지 않는다.
		requestUpload(deck).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("DECK_LIMIT_EXCEEDED"));

		deleteImage(deck, api.ifMatch(deck), failed).andExpect(status().isNoContent());
		requestUpload(deck).andExpect(status().isCreated());
		requestUpload(deck).andExpect(status().isBadRequest());

		deleteImage(deck, api.ifMatch(deck), uploading).andExpect(status().isNoContent());
		requestUpload(deck).andExpect(status().isCreated());
		assertThat(api.count("deck_image", deck.id())).isEqualTo(300);
	}

	// 올리는 중에 지운 경우: 올린 임시 파일은 저장소에 남아 있어도(수명 주기 규칙이 치운다) 행이 없으므로 처리로 넘어가지 않는다.
	@Test
	void UPLOADING_이미지를_삭제한_뒤_완료_알림을_보내면_404_NOT_FOUND다() throws Exception {
		TestDeck deck = api.createDeck();
		long imageId = images.upload(deck, TestImages.jpeg(640, 480), "image/jpeg");

		deleteImage(deck, api.ifMatch(deck), imageId).andExpect(status().isNoContent());

		mockMvc.perform(post("/api/deck/images/" + imageId + "/complete").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
		assertThat(api.count("deck_image", deck.id())).isZero();
	}

	@Test
	void 슬라이드가_쓰고_있는_이미지를_삭제하면_409_IMAGE_IN_USE이고_이미지는_남는다() throws Exception {
		TestDeck deck = api.createDeck();
		long photo = api.insertReadyImage(deck.id(), 1600, 900);
		long face = api.insertReadyImage(deck.id(), 800, 800);
		api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(photo));
		// 구성원 사진처럼 목록 안에 든 이미지 칸도 본다.
		long teamSlide = api.addSlide(deck, "TEAM",
				"{\"members\": [{\"name\": \"가\"}, {\"name\": \"나\", \"image\": {\"imageId\": %d}}]}".formatted(face));
		long versionBefore = api.version(deck);

		for (long imageId : List.of(photo, face)) {
			deleteImage(deck, api.ifMatch(deck), imageId).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("IMAGE_IN_USE"));
		}

		assertThat(JsonPath.<List<Integer>>read(images.list(deck), "$[*].id")).containsExactly((int) photo, (int) face);
		// 거절되면 트랜잭션이 통째로 취소되어 덱 버전도 오르지 않는다. 같은 If-Match로 다음 수정을 이어 갈 수 있다.
		assertThat(api.version(deck)).isEqualTo(versionBefore);

		// 슬라이드가 더 이상 쓰지 않으면 지울 수 있다.
		mockMvc
			.perform(delete("/api/deck/slides/" + teamSlide).header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, api.ifMatch(deck)))
			.andExpect(status().isNoContent());
		deleteImage(deck, api.ifMatch(deck), face).andExpect(status().isNoContent());
	}

	@Test
	void 처리_중인_이미지를_삭제하면_409이고_처리가_끝나면_READY가_된다() throws Exception {
		TestDeck deck = api.createDeck();
		// 변환에 들어온 처리를 붙잡아 둔다. 그동안 덱 이미지는 PROCESSING이다.
		CountDownLatch converting = new CountDownLatch(1);
		CountDownLatch finish = new CountDownLatch(1);
		doAnswer(call -> {
			converting.countDown();
			finish.await(10, TimeUnit.SECONDS);
			return call.callRealMethod();
		}).when(converter).convert(any());
		long imageId = images.upload(deck, TestImages.jpeg(640, 480), "image/jpeg");
		images.complete(deck, imageId);
		try {
			assertThat(converting.await(10, TimeUnit.SECONDS)).isTrue();
			long versionBefore = api.version(deck);

			deleteImage(deck, api.ifMatch(deck), imageId).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("IMAGES_PROCESSING"));

			assertThat(api.version(deck)).isEqualTo(versionBefore);
		}
		finally {
			finish.countDown();
		}

		assertThat(JsonPath.<String>read(images.awaitDone(deck, imageId), "$.status")).isEqualTo("READY");
	}

	@Test
	void 다른_덱의_이미지_ID로_삭제하면_404_NOT_FOUND이고_그_이미지는_남는다() throws Exception {
		TestDeck deck = api.createDeck();
		TestDeck other = api.createDeck();
		long imageId = api.insertReadyImage(deck.id(), 1600, 900);

		deleteImage(other, api.ifMatch(other), imageId).andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));

		getImage(deck, imageId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("READY"));
		assertThat(api.version(other)).isZero();
	}

	@Test
	void 같은_파일을_쓰는_다른_덱의_이미지는_삭제_뒤에도_그대로_보인다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		String contentHash = ImageProcessor.sha256Hex(photo);
		TestDeck first = api.createDeck();
		TestDeck second = api.createDeck();
		int firstId = JsonPath.read(images.process(first, photo, "image/jpeg"), "$.id");
		String secondImage = images.process(second, photo, "image/jpeg");

		deleteImage(first, api.ifMatch(first), firstId).andExpect(status().isNoContent());

		// 지운 것은 첫 덱의 덱 이미지 행뿐이다. 파일 행과 저장소의 파일(원본, 크기별 WebP)은 그대로다.
		assertThat(images.image(second, JsonPath.<Integer>read(secondImage, "$.id"))).isEqualTo(secondImage);
		assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM image_file WHERE content_hash = ?", Integer.class,
				contentHash))
			.isEqualTo(1);
		assertThatCode(() -> {
			s3.headObject(request -> request.bucket(TestcontainersConfiguration.PRIVATE_BUCKET)
				.key(ImageStorage.originalKey(contentHash)));
			s3.headObject(request -> request.bucket(TestcontainersConfiguration.PUBLIC_BUCKET)
				.key(ImageFile.variantKey(contentHash, 480)));
			s3.headObject(request -> request.bucket(TestcontainersConfiguration.PUBLIC_BUCKET)
				.key(ImageFile.variantKey(contentHash, 1080)));
		}).doesNotThrowAnyException();
	}

	@Test
	void 삭제와_슬라이드_저장이_동시에_와도_슬라이드가_없는_이미지를_가리키지_않는다() throws Exception {
		// 요청 두 개가 실제로 겹치는 것은 타이밍에 달려 있어서 여러 번 되풀이한다.
		int rounds = 20;
		try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
			for (int round = 0; round < rounds; round++) {
				TestDeck deck = api.createDeck();
				long imageId = api.insertReadyImage(deck.id(), 1600, 900);
				String ifMatch = api.ifMatch(deck);
				// 두 스레드가 모두 준비되면 함께 출발한다.
				CyclicBarrier start = new CyclicBarrier(2);

				// 같은 덱 버전으로 한쪽은 이미지를 지우고, 다른 쪽은 그 이미지를 넣은 슬라이드를 저장한다.
				// 둘 다 반영되면 슬라이드가 없는 이미지를 가리킨다.
				Future<Integer> deleting = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return deleteImage(deck, ifMatch, imageId).andReturn().getResponse().getStatus();
				});
				Future<Integer> saving = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return mockMvc
						.perform(post("/api/deck/slides").header(HttpHeaders.AUTHORIZATION, deck.bearer())
							.header(HttpHeaders.IF_MATCH, ifMatch)
							.contentType(MediaType.APPLICATION_JSON)
							.content("{\"layout\": \"FULL_PHOTO\", \"content\": {\"image\": {\"imageId\": %d}}}"
								.formatted(imageId)))
						.andReturn()
						.getResponse()
						.getStatus();
				});
				int deleteStatus = deleting.get(10, TimeUnit.SECONDS);
				int saveStatus = saving.get(10, TimeUnit.SECONDS);

				// 먼저 커밋한 쪽만 성공하고, 늦은 쪽은 덱 버전이 달라져 412다.
				assertThat(List.of(deleteStatus, saveStatus)).as("%d번째 시도", round + 1)
					.isIn(List.of(204, 412), List.of(412, 201));
				boolean imageExists = api.count("deck_image", deck.id()) == 1;
				boolean slideSaved = api.count("slide", deck.id()) == 3;
				assertThat(imageExists).as("%d번째 시도: 슬라이드가 저장됐으면 이미지가 남아 있다", round + 1).isEqualTo(slideSaved);
				assertThat(api.version(deck)).isEqualTo(Long.parseLong(ifMatch.replace("\"", "")) + 1);
			}
		}
	}

	@Test
	void 삭제_요청의_덱_버전이_지금과_다르면_412_VERSION_CONFLICT이고_이미지는_남는다() throws Exception {
		TestDeck deck = api.createDeck();
		long imageId = api.insertReadyImage(deck.id(), 1600, 900);
		String staleIfMatch = api.ifMatch(deck);
		api.addStatement(deck, "다른 탭에서 고친 내용");

		deleteImage(deck, staleIfMatch, imageId).andExpect(status().isPreconditionFailed())
			.andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

		getImage(deck, imageId).andExpect(status().isOk());
	}

	// 같은 덱에 같은 사진을 다시 올리면 새 ID는 먼저 있던 이미지로 합쳐진다. 그 먼저 있던 이미지를 지운 경우다.
	@Test
	void 먼저_있던_이미지를_삭제한_뒤_합쳐진_ID로_조회하면_404다() throws Exception {
		byte[] photo = TestImages.jpeg(1200, 900);
		TestDeck deck = api.createDeck();
		int existingId = JsonPath.read(images.process(deck, photo, "image/jpeg"), "$.id");
		long mergedId = images.upload(deck, photo, "image/jpeg");
		images.complete(deck, mergedId);
		assertThat(JsonPath.<Integer>read(images.awaitDone(deck, mergedId), "$.id")).isEqualTo(existingId);

		deleteImage(deck, api.ifMatch(deck), existingId).andExpect(status().isNoContent());

		getImage(deck, mergedId).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
		// 합쳐진 ID는 조회용 기록일 뿐이다. 그 ID로는 지울 것이 없다.
		deleteImage(deck, api.ifMatch(deck), mergedId).andExpect(status().isNotFound());
	}

	// 덱 이미지 행이 사라지면 "이미지의 마지막 상태 변경 시각"이 과거 값으로 돌아갈 수 있다. 덱 버전이 올라 ETag가 예전 값과 겹치지 않는다.
	@Test
	void 이미지를_삭제하면_공유_조회의_ETag가_바뀐다() throws Exception {
		TestDeck deck = api.createDeck();
		String etagBeforeUpload = shareEtag(deck);
		long imageId = api.insertReadyImage(deck.id(), 1600, 900);
		String etagWithImage = shareEtag(deck);

		deleteImage(deck, api.ifMatch(deck), imageId).andExpect(status().isNoContent());

		// 이미지가 없던 때의 ETag와도, 지우기 직전의 ETag와도 다르다.
		assertThat(shareEtag(deck)).isNotIn(etagBeforeUpload, etagWithImage);
	}

	private ResultActions deleteImage(TestDeck deck, String ifMatch, long imageId) throws Exception {
		return mockMvc.perform(delete("/api/deck/images/" + imageId).header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.header(HttpHeaders.IF_MATCH, ifMatch));
	}

	private ResultActions getImage(TestDeck deck, long imageId) throws Exception {
		return mockMvc.perform(get("/api/deck/images/" + imageId).header(HttpHeaders.AUTHORIZATION, deck.bearer()));
	}

	private ResultActions requestUpload(TestDeck deck) throws Exception {
		return mockMvc.perform(post("/api/deck/images/uploads").header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"contentType\": \"image/jpeg\", \"size\": %d}".formatted(MB)));
	}

	private String shareEtag(TestDeck deck) throws Exception {
		return mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
	}

}
