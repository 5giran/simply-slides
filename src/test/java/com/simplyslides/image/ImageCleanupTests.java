package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.ImageApi;

/**
 * Issue #50 완료 조건: 실패했거나 올리다 만 덱 이미지 정리 (docs/acceptance.md 3절 "정리").
 * 테스트 설정은 예약을 꺼 둔다(app.scheduling.enabled=false). 여기서는 정리를 직접 부르고,
 * 시간이 지난 것은 기다리지 않고 행의 상태 변경 시각을 과거로 돌려서 만든다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ImageCleanupTests {

	static final long MB = 1024 * 1024;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	ImageCleanupJob cleanup;

	DeckApi api;

	ImageApi images;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		images = new ImageApi(mockMvc);
	}

	@Test
	void 실패한_지_1시간이_지난_FAILED_덱_이미지는_지우고_지운_만큼_덱당_이미지_수_상한에_자리가_난다() throws Exception {
		TestDeck deck = api.createDeck();
		for (int i = 0; i < 298; i++) {
			api.insertDeckImage(deck.id(), null, "READY");
		}
		long old = staleImage(deck, "FAILED", 61);
		long recent = staleImage(deck, "FAILED", 59);
		// 300장: 더 받지 않는다.
		requestUpload(deck).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("DECK_LIMIT_EXCEEDED"));

		cleanup.run();

		assertThat(exists(old)).isFalse();
		assertThat(exists(recent)).as("1시간이 안 된 것은 남는다").isTrue();
		// 한 자리가 났다.
		requestUpload(deck).andExpect(status().isCreated());
		requestUpload(deck).andExpect(status().isBadRequest());
	}

	// 업로드 URL의 유효 시간은 5분, 여유는 10분이다(application.properties).
	@Test
	void 업로드_URL의_유효_시간에_여유를_더한_시간이_지난_UPLOADING_덱_이미지도_지우고_그_안의_것은_남는다() throws Exception {
		TestDeck deck = api.createDeck();
		long justIssued = images.requestUpload(deck, "image/jpeg", MB).id();
		long expiredWithinGrace = images.requestUpload(deck, "image/jpeg", MB).id();
		age(expiredWithinGrace, 14);
		long abandoned = images.requestUpload(deck, "image/jpeg", MB).id();
		age(abandoned, 16);

		cleanup.run();

		assertThat(exists(justIssued)).isTrue();
		assertThat(exists(expiredWithinGrace)).as("유효 시간은 지났지만 여유 안이다").isTrue();
		assertThat(exists(abandoned)).isFalse();
		// 지워진 이미지에 완료 알림이 뒤늦게 오면 없는 이미지다.
		mockMvc
			.perform(post("/api/deck/images/" + abandoned + "/complete").header(HttpHeaders.AUTHORIZATION,
					deck.bearer()))
			.andExpect(status().isNotFound());
	}

	@Test
	void READY와_PROCESSING_이미지는_오래되어도_지우지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		long ready = api.insertReadyImage(deck.id(), 1600, 900);
		age(ready, 60 * 24 * 30);
		long processing = staleImage(deck, "PROCESSING", 60 * 24 * 30);

		cleanup.run();

		assertThat(exists(ready)).isTrue();
		assertThat(exists(processing)).isTrue();
	}

	// 슬라이드 저장은 이미지가 이 덱의 것인지만 본다. 처리에 실패한 이미지를 가리키는 슬라이드가 있을 수 있다.
	@Test
	void 슬라이드가_쓰고_있는_이미지는_FAILED여도_지우지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		long used = api.insertDeckImage(deck.id(), null, "FAILED");
		long unused = api.insertDeckImage(deck.id(), null, "FAILED");
		api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(used));
		age(used, 120);
		age(unused, 120);

		cleanup.run();

		assertThat(exists(used)).isTrue();
		assertThat(exists(unused)).isFalse();
	}

	@Test
	void 정리는_덱_버전을_올리지_않아서_정리_전에_받은_덱_버전으로_보낸_수정이_성공하고_공유_조회의_내용도_그대로다() throws Exception {
		TestDeck deck = api.createDeck();
		long photo = api.insertReadyImage(deck.id(), 1600, 900);
		api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(photo));
		long failed = staleImage(deck, "FAILED", 120);
		// 편집 화면이 덱을 읽어 둔 시점.
		String ifMatch = api.etag(deck);
		String sharedBefore = shared(deck);

		cleanup.run();

		assertThat(exists(failed)).isFalse();
		assertThat(api.etag(deck)).isEqualTo(ifMatch);
		assertThat(shared(deck)).isEqualTo(sharedBefore);
		addStatement(deck, ifMatch).andExpect(status().isCreated());
	}

	@Test
	void 정리_중에도_그_덱의_슬라이드_저장과_이미지_업로드가_정상_처리된다() throws Exception {
		// 요청이 실제로 겹치는 것은 타이밍에 달려 있어서 여러 번 되풀이한다.
		int rounds = 20;
		try (ExecutorService threads = Executors.newFixedThreadPool(3)) {
			for (int round = 0; round < rounds; round++) {
				TestDeck deck = api.createDeck();
				List<Long> stale = new ArrayList<>();
				for (int i = 0; i < 20; i++) {
					stale.add(staleImage(deck, "FAILED", 120));
				}
				String ifMatch = api.ifMatch(deck);
				long version = api.version(deck);
				// 세 스레드가 모두 준비되면 함께 출발한다.
				CyclicBarrier start = new CyclicBarrier(3);

				Future<Integer> cleaning = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return cleanup.run();
				});
				Future<Integer> saving = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return addStatement(deck, ifMatch).andReturn().getResponse().getStatus();
				});
				Future<Integer> uploading = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return requestUpload(deck).andReturn().getResponse().getStatus();
				});
				cleaning.get(10, TimeUnit.SECONDS);

				assertThat(saving.get(10, TimeUnit.SECONDS)).as("%d번째 시도: 슬라이드 저장", round + 1).isEqualTo(201);
				assertThat(uploading.get(10, TimeUnit.SECONDS)).as("%d번째 시도: 업로드 URL", round + 1).isEqualTo(201);
				assertThat(stale).as("%d번째 시도: 오래된 이미지는 다 지워졌다", round + 1).noneMatch(this::exists);
				// 덱 버전을 올린 것은 슬라이드 저장 하나뿐이다.
				assertThat(api.version(deck)).isEqualTo(version + 1);
			}
		}
	}

	@Test
	void 정리와_그_이미지를_넣는_슬라이드_저장이_동시에_와도_슬라이드가_없는_이미지를_가리키지_않는다() throws Exception {
		int rounds = 30;
		try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
			for (int round = 0; round < rounds; round++) {
				TestDeck deck = api.createDeck();
				long imageId = staleImage(deck, "FAILED", 120);
				String ifMatch = api.ifMatch(deck);
				CyclicBarrier start = new CyclicBarrier(2);

				// 한쪽은 이 이미지를 지우려 하고, 다른 쪽은 이 이미지를 넣은 슬라이드를 저장한다.
				// 둘 다 반영되면 슬라이드가 없는 이미지를 가리킨다.
				Future<Integer> cleaning = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return cleanup.run();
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
				cleaning.get(10, TimeUnit.SECONDS);
				int saveStatus = saving.get(10, TimeUnit.SECONDS);

				// 저장이 먼저면 정리가 그 이미지를 건너뛰고(201, 이미지 남음), 정리가 먼저면 저장이 없는 이미지라서 거절된다(400, 이미지 없음).
				boolean slideSaved = api.count("slide", deck.id()) == 3;
				assertThat(saveStatus).as("%d번째 시도", round + 1).isEqualTo(slideSaved ? 201 : 400);
				assertThat(exists(imageId)).as("%d번째 시도: 슬라이드가 저장됐으면 이미지가 남아 있다", round + 1)
					.isEqualTo(slideSaved);
			}
		}
	}

	/** 상태가 바뀐 지 minutes분이 지난 덱 이미지를 만든다. */
	private long staleImage(TestDeck deck, String status, int minutes) {
		long id = api.insertDeckImage(deck.id(), null, status);
		age(id, minutes);
		return id;
	}

	private void age(long imageId, int minutes) {
		jdbcTemplate.update(
				"UPDATE deck_image SET status_changed_at = UTC_TIMESTAMP(6) - INTERVAL ? MINUTE WHERE id = ?", minutes,
				imageId);
	}

	private boolean exists(long imageId) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM deck_image WHERE id = ?", Integer.class, imageId) == 1;
	}

	private ResultActions requestUpload(TestDeck deck) throws Exception {
		return mockMvc.perform(post("/api/deck/images/uploads").header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"contentType\": \"image/jpeg\", \"size\": %d}".formatted(MB)));
	}

	private ResultActions addStatement(TestDeck deck, String ifMatch) throws Exception {
		return mockMvc.perform(post("/api/deck/slides").header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.header(HttpHeaders.IF_MATCH, ifMatch)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"layout\": \"STATEMENT\", \"content\": {\"text\": \"정리와 겹친 저장\"}}"));
	}

	private String shared(TestDeck deck) throws Exception {
		return mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

}
