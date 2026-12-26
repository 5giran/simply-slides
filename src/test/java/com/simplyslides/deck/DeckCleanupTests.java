package com.simplyslides.deck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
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
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * Issue #21: 오래 쓰이지 않은 덱을 지우는 예약 작업 (docs/acceptance.md 11절 "덱 정리").
 * 예약은 테스트 설정에서 꺼 두고 정리를 직접 부른다. 180일을 기다리지 않고 덱의 마지막 사용 시각을 과거로 돌린다.
 * 기준은 181일이다: 기간 180일에 기록 간격 하루를 더한다(기록이 실제 사용보다 하루까지 늦을 수 있다).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class DeckCleanupTests {

	static final long CUTOFF_HOURS = 181 * 24;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	DeckCleanupJob cleanup;

	@Autowired
	DeckRepository decks;

	DeckApi api;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		// 앞 테스트가 남긴 오래된 덱이 상한을 세는 테스트에 끼지 않게 한다.
		jdbcTemplate.update("DELETE FROM deck WHERE last_used_at < UTC_TIMESTAMP(6) - INTERVAL 100 DAY");
	}

	@Test
	void 마지막으로_쓰인_지_180일에_하루를_더한_시간이_지난_덱은_지우고_그_안의_덱은_남는다() throws Exception {
		TestDeck past = api.createDeck();
		TestDeck within = api.createDeck();
		TestDeck fresh = api.createDeck();
		api.lastUsedHoursAgo(past, CUTOFF_HOURS + 1);
		// 180일은 지났지만 기록 간격(하루)만큼 더 기다리는 중이다. 실제로는 180일이 안 됐을 수 있다.
		api.lastUsedHoursAgo(within, CUTOFF_HOURS - 1);

		int removed = cleanup.run();

		assertThat(removed).isEqualTo(1);
		assertThat(api.deckExists(past)).isFalse();
		assertThat(api.deckExists(within)).isTrue();
		assertThat(api.deckExists(fresh)).isTrue();
	}

	@Test
	void 지워진_덱의_슬라이드와_덱_이미지와_PDF_작업_행이_함께_사라지고_편집_토큰은_401_공유_토큰은_404가_된다() throws Exception {
		TestDeck deck = api.createDeck();
		api.addStatement(deck, "한 문장");
		long sharedFile = api.insertImageFile(1200, 800);
		api.insertDeckImage(deck.id(), sharedFile, "READY");
		api.insertDeckImage(deck.id(), null, "UPLOADING");
		api.insertPdfExport(deck.id(), api.version(deck), "READY");
		// 같은 사진을 쓰는 다른 덱. 이 덱의 것은 그대로여야 한다.
		TestDeck other = api.createDeck();
		long otherImage = api.insertDeckImage(other.id(), sharedFile, "READY");
		api.lastUsedHoursAgo(deck, CUTOFF_HOURS + 24);

		cleanup.run();

		assertThat(api.deckExists(deck)).isFalse();
		assertThat(api.count("slide", deck.id())).isZero();
		assertThat(api.count("deck_image", deck.id())).isZero();
		assertThat(api.count("pdf_export", deck.id())).isZero();
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
		mockMvc.perform(get("/api/p/" + deck.shareToken())).andExpect(status().isNotFound());
		// 덱 정리는 덱의 행만 지운다. 사진 파일의 행은 남는다(다른 덱이 쓰고 있다. 아무도 쓰지 않게 된 파일은 파일 정리가 지운다).
		assertThat(api.count("slide", other.id())).isEqualTo(2);
		assertThat(jdbcTemplate.queryForObject("SELECT image_file_id FROM deck_image WHERE id = ?", Long.class,
				otherImage))
			.isEqualTo(sharedFile);
	}

	// 다 만든 발표자료는 고치지 않고 보기만 한다. 수정 시각만 보면 이런 덱이 지워진다.
	@Test
	void 수정한_지_오래됐어도_기간_안에_공유_링크로_조회된_덱은_지우지_않는다() throws Exception {
		TestDeck viewed = api.createDeck();
		TestDeck abandoned = api.createDeck();
		for (TestDeck deck : List.of(viewed, abandoned)) {
			jdbcTemplate.update("""
					UPDATE deck SET updated_at = UTC_TIMESTAMP(6) - INTERVAL 400 DAY,
						last_used_at = UTC_TIMESTAMP(6) - INTERVAL 400 DAY WHERE id = ?
					""", deck.id());
		}
		// 정리가 돌기 전에 누가 공유 링크를 열었다.
		mockMvc.perform(get("/api/p/" + viewed.shareToken())).andExpect(status().isOk());

		cleanup.run();

		assertThat(api.deckExists(viewed)).isTrue();
		assertThat(api.deckExists(abandoned)).isFalse();
	}

	// 정리는 후보를 읽은 뒤 하나씩 지운다. 그 사이에 쓰인 덱을 지우면, 방금 연 발표자료가 눈앞에서 사라진다.
	@Test
	void 후보로_읽힌_뒤_지워지기_전에_다시_쓰인_덱은_지우지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		api.lastUsedHoursAgo(deck, CUTOFF_HOURS + 24);
		Instant before = Instant.now().minus(Duration.ofHours(CUTOFF_HOURS));

		// 정리가 하는 일을 두 단계로 나눠 부른다. 1) 후보를 읽는다.
		List<Deck> candidates = decks.findUnusedSince(before, Limit.of(10));
		assertThat(candidates).extracting(Deck::getId).containsExactly(deck.id());
		// 그 사이에 편집 화면이 열렸다.
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())).andExpect(status().isOk());
		// 2) 읽어 둔 후보를 지운다. 삭제 문장이 "지금도 오래됐는가"를 다시 확인한다.
		int deleted = decks.deleteIfUnusedSince(deck.id(), before);

		assertThat(deleted).isZero();
		assertThat(api.deckExists(deck)).isTrue();
		assertThat(api.count("slide", deck.id())).isEqualTo(2);
	}

	@Test
	void 한_번_실행은_상한까지만_지우고_가장_오래_쓰이지_않은_덱부터_지우며_남은_덱은_다음_실행이_지운다() throws Exception {
		DeckCleanupJob limited = jobWith(new DeckProperties.Cleanup(true, Duration.ofDays(180), 3));
		List<TestDeck> oldestFirst = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			TestDeck deck = api.createDeck();
			// 먼저 만든 덱일수록 더 오래 쓰이지 않았다.
			api.lastUsedHoursAgo(deck, CUTOFF_HOURS + 24 * (5 - i));
			oldestFirst.add(deck);
		}

		int first = limited.run();

		assertThat(first).isEqualTo(3);
		assertThat(oldestFirst.subList(0, 3)).noneMatch(api::deckExists);
		assertThat(oldestFirst.subList(3, 5)).allMatch(api::deckExists);

		int second = limited.run();

		assertThat(second).isEqualTo(2);
		assertThat(oldestFirst).noneMatch(api::deckExists);
		assertThat(limited.run()).isZero();
	}

	@Test
	void 정리_중에도_다른_덱의_요청이_정상_처리된다() throws Exception {
		// 요청이 실제로 겹치는 것은 타이밍에 달려 있어서 여러 번 되풀이한다.
		int rounds = 10;
		try (ExecutorService threads = Executors.newFixedThreadPool(5)) {
			for (int round = 0; round < rounds; round++) {
				// 지워질 덱 5개. 덱마다 딸린 행(슬라이드 2, 덱 이미지 20)이 있어서 지우는 데 시간이 걸린다.
				List<TestDeck> old = new ArrayList<>();
				for (int i = 0; i < 5; i++) {
					TestDeck deck = api.createDeck();
					for (int image = 0; image < 20; image++) {
						api.insertDeckImage(deck.id(), null, "FAILED");
					}
					api.lastUsedHoursAgo(deck, CUTOFF_HOURS + 24);
					old.add(deck);
				}
				// 지워지는 덱들 사이에 낀, 지금 쓰이는 덱.
				TestDeck live = api.createDeck();
				String ifMatch = api.ifMatch(live);
				// 다섯 스레드가 모두 준비되면 함께 출발한다.
				CyclicBarrier start = new CyclicBarrier(5);

				Future<Integer> cleaning = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return cleanup.run();
				});
				Future<Integer> creating = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return mockMvc
						.perform(post("/api/decks").contentType(MediaType.APPLICATION_JSON)
							.content("{\"title\": \"새 발표\", \"coverTitle\": \"정리와 겹친 덱\"}"))
						.andReturn()
						.getResponse()
						.getStatus();
				});
				Future<Integer> saving = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return mockMvc
						.perform(post("/api/deck/slides").header(HttpHeaders.AUTHORIZATION, live.bearer())
							.header(HttpHeaders.IF_MATCH, ifMatch)
							.contentType(MediaType.APPLICATION_JSON)
							.content("{\"layout\": \"STATEMENT\", \"content\": {\"text\": \"정리와 겹친 저장\"}}"))
						.andReturn()
						.getResponse()
						.getStatus();
				});
				Future<Integer> uploading = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return mockMvc
						.perform(post("/api/deck/images/uploads").header(HttpHeaders.AUTHORIZATION, live.bearer())
							.contentType(MediaType.APPLICATION_JSON)
							.content("{\"contentType\": \"image/jpeg\", \"size\": 1048576}"))
						.andReturn()
						.getResponse()
						.getStatus();
				});
				Future<Integer> viewing = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return mockMvc.perform(get("/api/p/" + live.shareToken())).andReturn().getResponse().getStatus();
				});

				assertThat(cleaning.get(10, TimeUnit.SECONDS)).as("%d번째 시도: 지운 덱 수", round + 1).isEqualTo(5);
				assertThat(creating.get(10, TimeUnit.SECONDS)).as("%d번째 시도: 덱 만들기", round + 1).isEqualTo(201);
				assertThat(saving.get(10, TimeUnit.SECONDS)).as("%d번째 시도: 슬라이드 저장", round + 1).isEqualTo(201);
				assertThat(uploading.get(10, TimeUnit.SECONDS)).as("%d번째 시도: 업로드 URL", round + 1).isEqualTo(201);
				assertThat(viewing.get(10, TimeUnit.SECONDS)).as("%d번째 시도: 공유 조회", round + 1).isEqualTo(200);
				assertThat(old).noneMatch(api::deckExists);
				assertThat(api.count("slide", live.id())).isEqualTo(3);
				assertThat(api.count("deck_image", live.id())).isEqualTo(1);
			}
		}
	}

	// 181일 만에 덱을 여는 바로 그 순간에 정리가 도는 경우. 누가 이기든 반쯤 지워진 덱이 남으면 안 된다.
	@Test
	void 정리와_그_덱을_여는_요청이_동시에_와도_덱은_통째로_남거나_통째로_지워진다() throws Exception {
		int rounds = 30;
		int kept = 0;
		try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
			for (int round = 0; round < rounds; round++) {
				TestDeck deck = api.createDeck();
				api.addStatement(deck, "한 문장");
				api.insertDeckImage(deck.id(), null, "FAILED");
				api.lastUsedHoursAgo(deck, CUTOFF_HOURS + 24);
				CyclicBarrier start = new CyclicBarrier(2);

				Future<Integer> cleaning = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return cleanup.run();
				});
				Future<Integer> opening = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
						.andReturn()
						.getResponse()
						.getStatus();
				});
				int removed = cleaning.get(10, TimeUnit.SECONDS);
				int openStatus = opening.get(10, TimeUnit.SECONDS);

				boolean exists = api.deckExists(deck);
				assertThat(removed).as("%d번째 시도: 지운 수와 덱의 상태가 맞는다", round + 1).isEqualTo(exists ? 0 : 1);
				if (exists) {
					// 여는 요청이 먼저 기록했다. 정리가 건너뛰었고 덱은 온전하다.
					assertThat(openStatus).as("%d번째 시도", round + 1).isEqualTo(200);
					assertThat(api.count("slide", deck.id())).isEqualTo(3);
					assertThat(api.count("deck_image", deck.id())).isEqualTo(1);
					assertThat(api.secondsSinceLastUse(deck)).isLessThan(60);
					kept++;
				}
				else {
					// 정리가 먼저 지웠다. 딸린 행도 함께 없다. 여는 요청은 지워지기 전에 읽었으면 200, 뒤면 401이다.
					assertThat(openStatus).as("%d번째 시도", round + 1).isIn(200, 401);
					assertThat(api.count("slide", deck.id())).isZero();
					assertThat(api.count("deck_image", deck.id())).isZero();
				}
			}
		}
		System.out.println("정리와 덱 열기가 겹친 %d번: 덱이 남은 것 %d번, 지워진 것 %d번".formatted(rounds, kept, rounds - kept));
	}

	@Test
	void 설정이_꺼져_있으면_오래된_덱도_지우지_않는다() throws Exception {
		DeckCleanupJob disabled = jobWith(new DeckProperties.Cleanup(false, Duration.ofDays(180), 100));
		TestDeck deck = api.createDeck();
		api.lastUsedHoursAgo(deck, CUTOFF_HOURS + 24 * 365);

		int removed = disabled.run();

		assertThat(removed).isZero();
		assertThat(api.deckExists(deck)).isTrue();
	}

	// Spring을 띄우지 않고 확인한다. 테스트 설정이 덮어쓰기 전의, 운영에 나가는 파일을 읽는다.
	@Test
	void 배포되는_기본값은_덱_정리_꺼짐이고_기간_180일_기록_간격_1일_주기_1시간_한_번에_100개다() throws Exception {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources()
			.addLast(new ResourcePropertySource(new ClassPathResource("application.properties")));
		Binder binder = Binder.get(environment);

		DeckProperties properties = binder.bind("app.deck", DeckProperties.class).get();

		// 켜는 환경 변수가 이 테스트를 돌리는 환경에 없어야 기본값을 본다.
		assertThat(System.getenv("DECK_CLEANUP_ENABLED")).isNull();
		assertThat(properties.cleanup().enabled()).isFalse();
		assertThat(properties.cleanup().unusedAfter()).isEqualTo(Duration.ofDays(180));
		assertThat(properties.usageRecordInterval()).isEqualTo(Duration.ofDays(1));
		assertThat(binder.bind("app.deck.cleanup.interval", Duration.class).get()).isEqualTo(Duration.ofHours(1));
		assertThat(properties.cleanup().batchSize()).isEqualTo(100);
	}

	private DeckCleanupJob jobWith(DeckProperties.Cleanup settings) {
		return new DeckCleanupJob(decks, new DeckProperties(Duration.ofDays(1), settings));
	}

}
