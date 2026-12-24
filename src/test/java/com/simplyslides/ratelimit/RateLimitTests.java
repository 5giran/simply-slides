package com.simplyslides.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.MutableClock;

/**
 * Issue #13 완료 조건: IP별 요청 횟수 제한 (docs/acceptance.md 8절, 숫자는 0절).
 * 다른 테스트는 제한을 풀어 두고 돈다(src/test/resources/config/application.properties). 여기서만 운영과 같은 숫자로 되돌린다.
 * 시간은 테스트용 시계로 돌린다(실제로 1분을 기다리지 않는다). 테스트끼리 횟수가 섞이지 않게 테스트마다 새 IP를 쓴다.
 */
@Import({ TestcontainersConfiguration.class, RateLimitTests.ClockConfiguration.class })
@SpringBootTest(properties = { "app.rate-limit.limits.deck-create=10", "app.rate-limit.limits.upload-url=60",
		"app.rate-limit.limits.pdf=5", "app.rate-limit.limits.stock-search=30", "app.rate-limit.limits.stock-import=30",
		"app.rate-limit.limits.url-import=10" })
@AutoConfigureMockMvc
class RateLimitTests {

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {

		// 앱의 시계 대신 이 시계가 주입된다.
		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(Instant.parse("2026-12-09T03:00:00Z"));
		}

	}

	static final AtomicInteger nextIp = new AtomicInteger();

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	StringRedisTemplate redis;

	@Autowired
	MutableClock clock;

	DeckApi api;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		// 테스트마다 새 구간에서 시작한다(도우미가 127.0.0.1로 만드는 덱의 횟수도 0부터다).
		clock.set(clock.instant().truncatedTo(ChronoUnit.MINUTES).plus(Duration.ofMinutes(1)));
	}

	@Test
	void 같은_IP로_1분_안에_덱_생성을_11번_하면_11번째는_429_RATE_LIMITED와_Retry_After다() throws Exception {
		String ip = newIp();
		// 구간(1분)이 시작되고 20초가 지난 때
		clock.advance(Duration.ofSeconds(20));

		for (int i = 1; i <= 10; i++) {
			createDeck(ip).andExpect(status().isCreated());
		}

		createDeck(ip).andExpect(status().isTooManyRequests())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
			// 이 구간이 끝날 때까지 남은 시간
			.andExpect(header().string(HttpHeaders.RETRY_AFTER, "40"));
		// 막힌 요청은 덱을 만들지 않았다. 그 뒤에도 구간이 끝날 때까지 계속 막힌다.
		clock.advance(Duration.ofMillis(39_500));
		createDeck(ip).andExpect(status().isTooManyRequests()).andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"));
	}

	@Test
	void 다른_IP의_요청은_이_제한에_영향을_받지_않는다() throws Exception {
		String busy = newIp();
		String other = newIp();
		for (int i = 1; i <= 10; i++) {
			createDeck(busy).andExpect(status().isCreated());
		}
		createDeck(busy).andExpect(status().isTooManyRequests());

		createDeck(other).andExpect(status().isCreated());
	}

	@Test
	void 일_분이_지나면_다시_덱을_만들_수_있다() throws Exception {
		String ip = newIp();
		for (int i = 1; i <= 10; i++) {
			createDeck(ip).andExpect(status().isCreated());
		}
		createDeck(ip).andExpect(status().isTooManyRequests());

		clock.advance(Duration.ofMinutes(1));

		createDeck(ip).andExpect(status().isCreated());
	}

	@Test
	void 덱_조회_같은_제한_대상이_아닌_요청은_횟수_제한을_받지_않는다() throws Exception {
		String ip = newIp();
		TestDeck deck = api.createDeck();
		// 이 IP는 덱 생성 한도를 다 썼다.
		for (int i = 1; i <= 10; i++) {
			createDeck(ip).andExpect(status().isCreated());
		}
		createDeck(ip).andExpect(status().isTooManyRequests());

		for (int i = 1; i <= 100; i++) {
			mockMvc.perform(get("/api/deck").with(from(ip)).header(HttpHeaders.AUTHORIZATION, deck.bearer()))
				.andExpect(status().isOk());
			mockMvc.perform(get("/api/p/{shareToken}", deck.shareToken()).with(from(ip))).andExpect(status().isOk());
		}
	}

	@Test
	void 업로드_URL_발급은_1분에_60번_PDF_요청은_5번까지이고_대상마다_따로_센다() throws Exception {
		String ip = newIp();
		TestDeck deck = api.createDeck();
		// PDF 요청이 렌더링까지 가지 않게, 처리 중인 사진을 둔다(409). 거절된 요청도 한 번으로 센다.
		api.insertDeckImage(deck.id(), null, "PROCESSING");

		for (int i = 1; i <= 5; i++) {
			requestPdf(deck, ip).andExpect(status().isConflict());
		}
		requestPdf(deck, ip).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"));

		// PDF 한도를 다 써도 업로드 URL 발급은 자기 한도대로 된다.
		for (int i = 1; i <= 60; i++) {
			requestUpload(deck, ip).andExpect(status().isCreated());
		}
		requestUpload(deck, ip).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("RATE_LIMITED"));
		// 덱 생성도 마찬가지다.
		createDeck(ip).andExpect(status().isCreated());
	}

	// Pixabay API 키가 없는 설정이라 Pixabay를 부르지 않는다. 검색은 200(available: false), 가져오기는 503으로 답하고, 그것도 한 번으로 센다.
	@Test
	void 같은_IP로_1분_안에_소재_검색을_31번_하면_31번째는_429_RATE_LIMITED다() throws Exception {
		String ip = newIp();
		TestDeck deck = api.createDeck();

		for (int i = 1; i <= 30; i++) {
			searchStock(deck, ip).andExpect(status().isOk());
		}

		searchStock(deck, ip).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
			.andExpect(header().exists(HttpHeaders.RETRY_AFTER));
		// 검색 한도를 다 써도 가져오기는 자기 한도대로 센다.
		importStock(deck, ip).andExpect(status().isServiceUnavailable());
	}

	@Test
	void 같은_IP로_1분_안에_소재_가져오기를_31번_하면_31번째는_429_RATE_LIMITED다() throws Exception {
		String ip = newIp();
		TestDeck deck = api.createDeck();

		for (int i = 1; i <= 30; i++) {
			importStock(deck, ip).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("STOCK_UNAVAILABLE"));
		}

		importStock(deck, ip).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
			.andExpect(header().exists(HttpHeaders.RETRY_AFTER));
		assertThat(api.count("deck_image", deck.id())).isZero();
	}

	// 이 컴퓨터를 가리키는 주소라서 바깥으로 나가지 않는다. 요청은 받고(202), 내려받는 작업이 연결 전에 BLOCKED_ADDRESS로 끝낸다. 그것도 한 번으로 센다.
	@Test
	void 같은_IP로_1분_안에_URL_가져오기를_11번_하면_11번째는_429_RATE_LIMITED다() throws Exception {
		String ip = newIp();
		TestDeck deck = api.createDeck();

		for (int i = 1; i <= 10; i++) {
			importUrl(deck, ip).andExpect(status().isAccepted());
		}

		importUrl(deck, ip).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
			.andExpect(header().exists(HttpHeaders.RETRY_AFTER));
		// 막힌 요청은 덱 이미지를 만들지 않았다.
		assertThat(api.count("deck_image", deck.id())).isEqualTo(10);
		// URL 가져오기 한도를 다 써도 업로드 URL 발급은 자기 한도대로 된다.
		requestUpload(deck, ip).andExpect(status().isCreated());
	}

	@Test
	void 편집_토큰이_틀린_요청은_401로_끝나고_횟수를_쓰지_않는다() throws Exception {
		String ip = newIp();
		TestDeck deck = api.createDeck();
		for (int i = 1; i <= 20; i++) {
			mockMvc.perform(post("/api/deck/pdf").with(from(ip)).header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token"))
				.andExpect(status().isUnauthorized());
		}

		// 같은 IP의 올바른 요청은 한도(5)를 그대로 쓸 수 있다.
		api.insertDeckImage(deck.id(), null, "PROCESSING");
		for (int i = 1; i <= 5; i++) {
			requestPdf(deck, ip).andExpect(status().isConflict());
		}
	}

	@Test
	void IPv6는_앞_64비트가_같은_주소를_한_사람으로_센다() throws Exception {
		int n = nextIp.incrementAndGet();
		String home = "2001:db8:%x:1::".formatted(n);
		for (int i = 1; i <= 10; i++) {
			// 같은 /64 대역 안에서 주소를 바꿔 가며 보낸다.
			createDeck(home + Integer.toHexString(i)).andExpect(status().isCreated());
		}

		createDeck(home + "ffff").andExpect(status().isTooManyRequests());
		// 다른 /64 대역은 따로 센다.
		createDeck("2001:db8:%x:2::1".formatted(n)).andExpect(status().isCreated());
	}

	@Test
	void 한꺼번에_온_요청도_한도만큼만_통과한다() throws Exception {
		String ip = newIp();
		List<Callable<Integer>> requests = new ArrayList<>();
		for (int i = 0; i < 30; i++) {
			requests.add(() -> createDeck(ip).andReturn().getResponse().getStatus());
		}

		List<Integer> statuses = new ArrayList<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(30)) {
			for (Future<Integer> future : pool.invokeAll(requests)) {
				statuses.add(future.get());
			}
		}

		assertThat(statuses).filteredOn(status -> status == 201).hasSize(10);
		assertThat(statuses).filteredOn(status -> status == 429).hasSize(20);
	}

	@Test
	void 횟수_키에는_처음_올릴_때_만료_시간이_함께_걸린다() throws Exception {
		String ip = newIp();
		createDeck(ip).andExpect(status().isCreated());
		createDeck(ip).andExpect(status().isCreated());

		String key = RateLimiter.key(RateLimitTarget.DECK_CREATE, ip, clock.millis() / 60_000);
		assertThat(redis.opsForValue().get(key)).isEqualTo("2");
		// 구간 길이(1분)만큼. 만료 시간이 없으면 -1이다.
		assertThat(redis.getExpire(key, TimeUnit.MILLISECONDS)).isBetween(50_000L, 60_000L);
	}

	private String newIp() {
		int n = nextIp.incrementAndGet();
		return "198.51.%d.%d".formatted(n / 250, n % 250 + 1);
	}

	private static RequestPostProcessor from(String ip) {
		return request -> {
			request.setRemoteAddr(ip);
			return request;
		};
	}

	private ResultActions createDeck(String ip) throws Exception {
		return mockMvc.perform(post("/api/decks").with(from(ip))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"title\": \"덱\", \"coverTitle\": \"표지\"}"));
	}

	private ResultActions requestPdf(TestDeck deck, String ip) throws Exception {
		return mockMvc.perform(post("/api/deck/pdf").with(from(ip)).header(HttpHeaders.AUTHORIZATION, deck.bearer()));
	}

	private ResultActions searchStock(TestDeck deck, String ip) throws Exception {
		return mockMvc.perform(get("/api/stock-photos").param("query", "cat").with(from(ip)).header(HttpHeaders.AUTHORIZATION, deck.bearer()));
	}

	private ResultActions importStock(TestDeck deck, String ip) throws Exception {
		return mockMvc.perform(post("/api/deck/images/pixabay").with(from(ip))
			.header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"photoId\": 113735}"));
	}

	private ResultActions importUrl(TestDeck deck, String ip) throws Exception {
		return mockMvc.perform(post("/api/deck/images/url").with(from(ip))
			.header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"url\": \"http://127.0.0.1/photo.jpg\"}"));
	}

	private ResultActions requestUpload(TestDeck deck, String ip) throws Exception {
		return mockMvc.perform(post("/api/deck/images/uploads").with(from(ip))
			.header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"contentType\": \"image/jpeg\", \"size\": 1000}"));
	}

}
