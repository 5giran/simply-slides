package com.simplyslides.stock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.FakePixabay;
import com.simplyslides.support.FakePixabay.Reply;
import com.simplyslides.support.FakePixabayConfiguration;

/**
 * Issue #18 완료 조건: 같은 소재 검색의 동시 요청 합치기 (docs/acceptance.md 4절 "확장").
 * 요청들이 실제로 겹쳐야 의미가 있다. 차례로 처리되면 뒤 요청은 캐시에서 답을 받아서, 합치지 않아도 Pixabay 호출이 1번이다.
 * 그래서 가짜 Pixabay가 0.5초 뒤에 답하게 하고, 요청들을 스레드 하나씩에 실어 함께 출발시킨다.
 * 가짜 Pixabay가 답할 때는 모든 요청이 이미 들어와 기다리는 중이다. 정말 겹쳤는지도 확인한다(assertOverlapped).
 */
@Import({ TestcontainersConfiguration.class, FakePixabayConfiguration.class })
@SpringBootTest
@AutoConfigureMockMvc
class StockSearchCoalescingTests {

	// 가짜 Pixabay가 답하기까지의 시간. Pixabay 호출 시간 상한(테스트에서는 1초)보다 짧다.
	static final Duration SLOW = Duration.ofMillis(500);

	// 요청 하나의 응답 본문과, 보낸 때와 받은 때(System.nanoTime).
	record Answer(String body, long startedAt, long endedAt) {
	}

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	FakePixabay pixabay;

	@Autowired
	StringRedisTemplate redis;

	TestDeck deck;

	@BeforeEach
	void setUp() throws Exception {
		deck = new DeckApi(mockMvc, jdbcTemplate).createDeck();
		pixabay.reset();
		// 앞 테스트가 429를 받아 남긴 "쉬는 중" 표시를 지운다.
		redis.delete(StockCache.PAUSED_KEY);
	}

	@Test
	void 캐시에_없는_같은_검색어_요청_10개가_동시에_들어오면_Pixabay_호출은_1번이다() throws Exception {
		String query = newQuery();
		pixabay.apiReplies(params -> pixabay.real(params).after(SLOW));

		List<Answer> answers = searchTogether(Collections.nCopies(10, new SearchQuery(query, 1)));

		assertOverlapped(answers);
		assertThat(pixabay.searchCalls()).hasSize(1);
		// 10개 모두 그 한 번의 결과(견본의 사진 3장)를 받았다.
		assertThat(answers).allSatisfy(answer -> {
			assertThat(JsonPath.<Boolean>read(answer.body(), "$.available")).isTrue();
			assertThat(JsonPath.<Integer>read(answer.body(), "$.photos.length()")).isEqualTo(3);
		});
		assertThat(answers).extracting(Answer::body).containsOnly(answers.getFirst().body());
	}

	@Test
	void 그_한_번의_호출이_실패하면_기다리던_요청도_모두_available_false를_받고_실패가_끝난_뒤의_검색은_다시_부른다() throws Exception {
		String query = newQuery();
		pixabay.apiReplies(Reply.error(500, "Internal Server Error").after(SLOW));

		List<Answer> answers = searchTogether(Collections.nCopies(10, new SearchQuery(query, 1)));

		assertOverlapped(answers);
		assertThat(pixabay.searchCalls()).hasSize(1);
		assertThat(answers).allSatisfy(answer -> {
			assertThat(JsonPath.<Boolean>read(answer.body(), "$.available")).isFalse();
			assertThat(JsonPath.<Integer>read(answer.body(), "$.photos.length()")).isZero();
		});

		// 실패는 캐시에 남지 않고 "받아 오는 중" 표시도 남지 않는다. Pixabay가 살아나면 같은 검색이 다시 부른다.
		pixabay.apiReplies(pixabay::real);
		search(query, 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andExpect(jsonPath("$.photos.length()").value(3));
		assertThat(pixabay.searchCalls()).hasSize(2);
	}

	@Test
	void 검색어나_페이지가_다른_요청은_동시에_들어와도_합치지_않는다() throws Exception {
		String query = newQuery();
		String other = newQuery();
		pixabay.apiReplies(params -> pixabay.real(params).after(SLOW));

		List<Answer> answers = searchTogether(
				List.of(new SearchQuery(query, 1), new SearchQuery(query, 2), new SearchQuery(other, 1)));

		assertOverlapped(answers);
		assertThat(pixabay.searchCalls()).extracting(params -> params.get("q") + " " + params.get("page"))
			.containsExactlyInAnyOrder(query + " 1", query + " 2", other + " 1");
		assertThat(answers)
			.allSatisfy(answer -> assertThat(JsonPath.<Boolean>read(answer.body(), "$.available")).isTrue());
	}

	/** 검색마다 스레드를 하나씩 두고, 모두 준비되면 함께 출발시킨다. 응답을 다 받으면 돌아온다. */
	private List<Answer> searchTogether(List<SearchQuery> searches) throws Exception {
		CyclicBarrier start = new CyclicBarrier(searches.size());
		try (ExecutorService threads = Executors.newFixedThreadPool(searches.size())) {
			List<Future<Answer>> sent = new ArrayList<>();
			for (SearchQuery each : searches) {
				sent.add(threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					long startedAt = System.nanoTime();
					String body = search(each.text(), each.page()).andExpect(status().isOk())
						.andReturn()
						.getResponse()
						.getContentAsString();
					return new Answer(body, startedAt, System.nanoTime());
				}));
			}
			List<Answer> answers = new ArrayList<>();
			for (Future<Answer> each : sent) {
				answers.add(each.get(10, TimeUnit.SECONDS));
			}
			return answers;
		}
	}

	// 겹쳤다는 증거: 가장 늦게 출발한 요청도, 가장 먼저 끝난 요청보다 먼저 출발했다.
	// 그러니 어느 요청이 출발할 때도 캐시에는 아직 결과가 없었다(결과는 Pixabay가 답한 뒤에야 캐시에 들어간다).
	private static void assertOverlapped(List<Answer> answers) {
		long lastStart = answers.stream().mapToLong(Answer::startedAt).max().orElseThrow();
		long firstEnd = answers.stream().mapToLong(Answer::endedAt).min().orElseThrow();
		assertThat(lastStart).as("모든 요청이 첫 응답이 나오기 전에 출발했다").isLessThan(firstEnd);
	}

	private ResultActions search(String query, int page) throws Exception {
		return mockMvc.perform(get("/api/stock-photos").param("query", query)
			.param("page", Integer.toString(page))
			.header(HttpHeaders.AUTHORIZATION, deck.bearer()));
	}

	// 테스트마다 다른 검색어(캐시가 섞이지 않는다).
	private static String newQuery() {
		return "flower " + UUID.randomUUID();
	}

}
