package com.simplyslides.stock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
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
 * Issue #12 완료 조건: 무료 소재 검색 (docs/acceptance.md 4절 "검색").
 * 실제 Pixabay 대신 가짜 서버를 부른다. 가짜 서버는 실제 Pixabay에서 받아 둔 응답을 돌려주고, 받은 요청을 기억한다.
 * 시간 상한만 3초 대신 1초로 줄였다. 테스트끼리 캐시가 섞이지 않게 테스트마다 다른 검색어를 쓴다.
 */
@Import({ TestcontainersConfiguration.class, FakePixabayConfiguration.class })
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class StockSearchTests {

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
	void 검색_결과의_각_사진에_사진_ID_미리보기_주소_둘_가로세로_작가_이름_작가_링크_사진_페이지_링크가_있다() throws Exception {
		String body = search(newQuery(), 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andReturn()
			.getResponse()
			.getContentAsString();

		// 견본(src/test/resources/pixabay/search.json)의 사진 3장
		List<Map<String, Object>> photos = JsonPath.read(body, "$.photos");
		assertThat(photos).hasSize(3);
		assertThat(photos.getFirst()).containsOnlyKeys("id", "thumbnailUrl", "previewUrl", "width", "height",
				"authorName", "authorUrl", "sourceUrl");
		assertThat(photos.getFirst()).containsEntry("id", 113735)
			.containsEntry("thumbnailUrl", "https://cdn.pixabay.com/photo/2013/05/26/12/14/flower-113735_150.jpg")
			.containsEntry("width", 640)
			.containsEntry("height", 355)
			.containsEntry("authorName", "blizniak")
			.containsEntry("authorUrl", "https://pixabay.com/users/817/")
			.containsEntry("sourceUrl", "https://pixabay.com/photos/flower-rose-garden-yellow-rose-113735/");
		assertThat((String) photos.getFirst().get("previewUrl")).startsWith("https://pixabay.com/get/").endsWith("_640.jpg");
	}

	@Test
	void 같은_검색어를_두_번_검색하면_Pixabay_호출은_1번이다() throws Exception {
		String query = newQuery();

		String first = search(query, 1).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		String second = search(query, 1).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

		assertThat(pixabay.searchCalls()).hasSize(1);
		assertThat(second).isEqualTo(first);
		// 페이지가 다르면 다른 검색이다.
		search(query, 2).andExpect(status().isOk());
		assertThat(pixabay.searchCalls()).hasSize(2);
	}

	@Test
	void 검색어_Cat과_cat은_같은_캐시를_쓴다() throws Exception {
		String id = UUID.randomUUID().toString();

		search(" Cat  " + id + " ", 1).andExpect(status().isOk());
		search("cat " + id, 1).andExpect(status().isOk()).andExpect(jsonPath("$.photos.length()").value(3));
		search("CAT \t " + id.toUpperCase(), 1).andExpect(status().isOk());

		assertThat(pixabay.searchCalls()).hasSize(1);
	}

	@Test
	void 검색_결과는_24시간_동안_캐시에_있고_API_키와_Pixabay_응답_원문은_담지_않는다() throws Exception {
		String query = newQuery();

		search(query, 1).andExpect(status().isOk());

		String key = StockCache.searchKey(SearchQuery.of(query, 1));
		assertThat(redis.getExpire(key, TimeUnit.MINUTES)).isBetween(24 * 60L - 1, 24 * 60L);
		assertThat(redis.opsForValue().get(key)).contains("\"id\":113735")
			.doesNotContain(FakePixabay.API_KEY)
			// 우리가 쓰지 않는 Pixabay의 칸
			.doesNotContain("tags")
			.doesNotContain("userImageURL");
	}

	@Test
	void 결과가_0장인_검색도_캐시한다() throws Exception {
		String query = newQuery();
		pixabay.apiReplies(Reply.json("{\"total\":0,\"totalHits\":0,\"hits\":[]}"));

		search(query, 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(true));
		search(query, 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andExpect(jsonPath("$.photos").isEmpty());

		assertThat(pixabay.searchCalls()).hasSize(1);
	}

	@Test
	void 실패한_검색은_캐시하지_않는다() throws Exception {
		String query = newQuery();
		pixabay.apiReplies(Reply.error(500, "Internal Server Error"));
		search(query, 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
		pixabay.apiReplies(Reply.json(FakePixabay.fixture("search.json")).after(FakePixabayConfiguration.TOO_SLOW));
		search(query, 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));

		// Pixabay가 살아나면 같은 검색이 바로 결과를 받는다.
		pixabay.apiReplies(pixabay::real);
		search(query, 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andExpect(jsonPath("$.photos.length()").value(3));

		assertThat(pixabay.searchCalls()).hasSize(3);
	}

	@Test
	void Pixabay에_보내는_요청은_사진만_모든_연령용만_한_페이지_20장이다() throws Exception {
		search(newQuery(), 3).andExpect(status().isOk());

		assertThat(pixabay.searchCalls()).hasSize(1);
		assertThat(pixabay.searchCalls().getFirst()).containsEntry("image_type", "photo")
			.containsEntry("safesearch", "true")
			.containsEntry("per_page", "20")
			.containsEntry("page", "3")
			.containsEntry("key", FakePixabay.API_KEY);
	}

	@Test
	void 검색어에_한글이_있으면_lang_ko_없으면_lang_en으로_보낸다() throws Exception {
		String korean = "노란 꽃 " + UUID.randomUUID();
		String english = "Yellow Flower " + UUID.randomUUID();

		search(korean, 1).andExpect(status().isOk());
		search(english, 1).andExpect(status().isOk());

		// 검색어는 정규화한 값(소문자)이 한 덩어리로 간다. 공백과 한글이 깨지지 않는다.
		assertThat(pixabay.searchCalls()).hasSize(2);
		assertThat(pixabay.searchCalls().get(0)).containsEntry("lang", "ko").containsEntry("q", korean);
		assertThat(pixabay.searchCalls().get(1)).containsEntry("lang", "en").containsEntry("q", english.toLowerCase());
	}

	@Test
	void 검색어의_특수_문자는_다른_파라미터가_되지_않는다() throws Exception {
		String query = "cat&safesearch=false&per_page=200 #+ " + UUID.randomUUID();

		search(query, 1).andExpect(status().isOk());

		assertThat(pixabay.searchCalls().getFirst()).containsEntry("q", query)
			.containsEntry("safesearch", "true")
			.containsEntry("per_page", "20");
	}

	@Test
	void 페이지가_0이나_26이면_또는_검색어가_비었거나_100자를_넘으면_400이고_Pixabay_호출은_0번이다() throws Exception {
		search("cat", 0).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		search("cat", 26).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		search("", 1).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		search("   ", 1).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		search("a".repeat(101), 1).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		// 검색어가 아예 없거나 페이지가 숫자가 아닌 요청
		mockMvc.perform(get("/api/stock-photos").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		mockMvc.perform(get("/api/stock-photos").param("query", "cat")
				.param("page", "two")
				.header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

		assertThat(pixabay.apiCalls()).isEmpty();
	}

	@Test
	void 페이지를_보내지_않으면_1쪽이다() throws Exception {
		mockMvc.perform(get("/api/stock-photos").param("query", newQuery()).header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.photos.length()").value(3));

		assertThat(pixabay.searchCalls().getFirst()).containsEntry("page", "1");
	}

	@Test
	void Pixabay가_시간_상한_안에_응답하지_않으면_빈_목록과_200을_반환한다() throws Exception {
		pixabay.apiReplies(Reply.json(FakePixabay.fixture("search.json")).after(FakePixabayConfiguration.TOO_SLOW));

		long begin = System.nanoTime();
		search(newQuery(), 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(false))
			.andExpect(jsonPath("$.photos").isEmpty());

		// 가짜 서버의 지연(3초)을 다 기다리지 않고 상한(테스트에서는 1초)에서 끊었다.
		assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofMillis(2500));
	}

	@Test
	void Pixabay가_429나_500을_반환하면_빈_목록과_200을_반환한다() throws Exception {
		pixabay.apiReplies(Reply.error(500, "Internal Server Error"));
		search(newQuery(), 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(false))
			.andExpect(jsonPath("$.photos").isEmpty());

		pixabay.apiReplies(Reply.error(429, "[ERROR 429] API rate limit exceeded").withHeader("X-RateLimit-Reset", "1"));
		search(newQuery(), 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(false))
			.andExpect(jsonPath("$.photos").isEmpty());
		assertThat(pixabay.apiCalls()).hasSize(2);
	}

	@Test
	void Pixabay가_429를_주면_X_RateLimit_Reset의_시간_동안은_다른_검색어로_검색해도_Pixabay_호출이_0번이다() throws Exception {
		pixabay.apiReplies(Reply.error(429, "[ERROR 429] API rate limit exceeded").withHeader("X-RateLimit-Reset", "37"));
		search(newQuery(), 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
		assertThat(pixabay.apiCalls()).hasSize(1);
		// Pixabay가 말한 시간만큼 표시가 남는다.
		assertThat(redis.getExpire(StockCache.PAUSED_KEY, TimeUnit.SECONDS)).isBetween(35L, 37L);

		// Pixabay는 다시 정상이지만, 쉬는 동안에는 부르지 않는다.
		pixabay.apiReplies(pixabay::real);
		search(newQuery(), 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(false))
			.andExpect(jsonPath("$.photos").isEmpty());
		search(newQuery(), 2).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
		assertThat(pixabay.apiCalls()).hasSize(1);

		// 쉬는 시간이 끝나면(표시가 사라지면) 다시 부른다.
		redis.delete(StockCache.PAUSED_KEY);
		search(newQuery(), 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(true));
		assertThat(pixabay.apiCalls()).hasSize(2);
	}

	@Test
	void 쉬는_동안에도_캐시에_있는_검색은_답한다() throws Exception {
		String cached = newQuery();
		search(cached, 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(true));
		pixabay.apiReplies(Reply.error(429, "[ERROR 429] API rate limit exceeded").withHeader("X-RateLimit-Reset", "30"));
		search(newQuery(), 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));

		search(cached, 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andExpect(jsonPath("$.photos.length()").value(3));
	}

	@Test
	void Pixabay의_429에_헤더가_없거나_이상하면_60초를_넘지_않게_쉰다() throws Exception {
		pixabay.apiReplies(Reply.error(429, "[ERROR 429] API rate limit exceeded"));
		search(newQuery(), 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
		assertThat(redis.getExpire(StockCache.PAUSED_KEY, TimeUnit.SECONDS)).isBetween(58L, 60L);

		redis.delete(StockCache.PAUSED_KEY);
		pixabay.apiReplies(Reply.error(429, "[ERROR 429] API rate limit exceeded").withHeader("X-RateLimit-Reset", "86400"));
		search(newQuery(), 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
		assertThat(redis.getExpire(StockCache.PAUSED_KEY, TimeUnit.SECONDS)).isBetween(58L, 60L);
	}

	@Test
	void Pixabay가_JSON이_아닌_것을_200으로_주거나_키가_틀렸다고_해도_빈_목록과_200이다() throws Exception {
		pixabay.apiReplies(Reply.json("<html>maintenance</html>"));
		search(newQuery(), 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));

		pixabay.apiReplies(Reply.error(400, FakePixabay.fixture("invalid-key.txt")));
		search(newQuery(), 1).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false));
	}

	@Test
	void 결과가_없으면_빈_목록이고_available은_true다() throws Exception {
		pixabay.apiReplies(Reply.json("{\"total\":0,\"totalHits\":0,\"hits\":[]}"));

		search(newQuery(), 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andExpect(jsonPath("$.photos").isEmpty());
	}

	@Test
	void 결과의_끝을_넘은_페이지는_빈_목록이고_available은_true다() throws Exception {
		// 실제 Pixabay가 27쪽에 준 응답(400과 글자 한 줄)
		pixabay.apiReplies(Reply.error(400, FakePixabay.fixture("page-out-of-range.txt")));

		String query = newQuery();
		search(query, 7).andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(true))
			.andExpect(jsonPath("$.photos").isEmpty());

		// 장애가 아니라 "더 없음"이라서 캐시한다. 화면이 끝에서 계속 물어도 Pixabay 한도를 쓰지 않는다.
		search(query, 7).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(true));
		assertThat(pixabay.searchCalls()).hasSize(1);
	}

	@Test
	void 작가_링크와_사진_페이지_링크는_pixabay_주소일_때만_내려간다() throws Exception {
		pixabay.apiReplies(Reply.json("""
				{"total":1,"totalHits":1,"hits":[{"id":7,"pageURL":"javascript:alert(1)","userURL":"https://evil.example/users/1/",
				"previewURL":"https://cdn.pixabay.com/photo/a_150.jpg","webformatURL":"https://pixabay.com/get/a_640.jpg",
				"webformatWidth":640,"webformatHeight":480,"largeImageURL":"https://pixabay.com/get/a_1280.jpg","user":"<b>작가</b>"}]}
				"""));

		search(newQuery(), 1).andExpect(status().isOk())
			.andExpect(jsonPath("$.photos[0].id").value(7))
			// 이름은 받은 글자 그대로다(HTML로 바꾸지 않는다). 화면이 텍스트로 넣는다.
			.andExpect(jsonPath("$.photos[0].authorName").value("<b>작가</b>"))
			.andExpect(jsonPath("$.photos[0].authorUrl").doesNotExist())
			.andExpect(jsonPath("$.photos[0].sourceUrl").doesNotExist());
	}

	@Test
	void 응답과_서버_로그_어디에도_Pixabay_API_키가_없다(CapturedOutput output) throws Exception {
		// 성공, 시간 초과, 오류 응답, 연결 실패가 아닌 한도 초과까지 한 번씩 지나간다.
		assertNoKey(search(newQuery(), 1).andReturn().getResponse());
		pixabay.apiReplies(Reply.json("{}").after(FakePixabayConfiguration.TOO_SLOW));
		assertNoKey(search(newQuery(), 1).andReturn().getResponse());
		pixabay.apiReplies(Reply.error(500, "boom"));
		assertNoKey(search(newQuery(), 1).andReturn().getResponse());
		pixabay.apiReplies(Reply.json("not json"));
		assertNoKey(search(newQuery(), 1).andReturn().getResponse());
		// 429는 마지막에 둔다. 받고 나면 쉬는 동안 Pixabay를 부르지 않는다.
		pixabay.apiReplies(Reply.error(429, "[ERROR 429] API rate limit exceeded").withHeader("X-RateLimit-Reset", "1"));
		assertNoKey(search(newQuery(), 1).andReturn().getResponse());
		assertThat(pixabay.apiCalls()).hasSize(5);

		// 가짜 서버는 키를 받았다(보내긴 보냈다). 실패가 로그에 남았지만 키는 없다.
		assertThat(pixabay.apiCalls()).allSatisfy(params -> assertThat(params).containsEntry("key", FakePixabay.API_KEY));
		assertThat(output.getAll()).contains("소재 검색을 할 수 없음").doesNotContain(FakePixabay.API_KEY);
	}

	@Test
	void 편집_토큰_없이_검색하면_401이다() throws Exception {
		mockMvc.perform(get("/api/stock-photos").param("query", "cat").param("page", "1"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
		mockMvc.perform(get("/api/stock-photos").param("query", "cat")
				.param("page", "1")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + deck.shareToken()))
			.andExpect(status().isUnauthorized());

		assertThat(pixabay.apiCalls()).isEmpty();
	}

	private static void assertNoKey(MockHttpServletResponse response) throws Exception {
		assertThat(response.getStatus()).isEqualTo(200);
		assertThat(response.getContentAsString()).doesNotContain(FakePixabay.API_KEY);
		for (String name : response.getHeaderNames()) {
			assertThat(response.getHeaders(name)).as(name).noneMatch(value -> value.contains(FakePixabay.API_KEY));
		}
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
