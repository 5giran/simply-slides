package com.simplyslides.deck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.QueryCounter;

import jakarta.persistence.EntityManagerFactory;

/**
 * Issue #21: 덱이 마지막으로 쓰인 시각의 기록 (docs/acceptance.md 11절 "마지막 사용 시각").
 * 기록 간격은 하루다(app.deck.usage-record-interval). 시간이 지난 것은 기다리지 않고 행의 시각을 과거로 돌려서 만든다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class DeckUsageTests {

	// "지금으로 바뀌었다"를 이 초 안으로 본다. 과거로 돌린 값(하루 이상)과는 헷갈릴 수 없는 크기다.
	static final long JUST_NOW = 60;

	static final long HOURS_2_DAYS = 48;

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	EntityManagerFactory entityManagerFactory;

	DeckApi api;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
	}

	@Test
	void 새_덱의_마지막_사용_시각은_만든_시각이다() throws Exception {
		TestDeck deck = api.createDeck();

		Integer sameAsCreated = jdbcTemplate.queryForObject("SELECT last_used_at = created_at FROM deck WHERE id = ?",
				Integer.class, deck.id());

		assertThat(sameAsCreated).isEqualTo(1);
		assertThat(api.secondsSinceLastUse(deck)).isLessThan(JUST_NOW);
	}

	@Test
	void 마지막_사용_시각이_하루보다_오래된_덱을_공유_링크로_조회하면_지금으로_바뀌고_304로_답한_조회도_같다() throws Exception {
		TestDeck deck = api.createDeck();
		api.lastUsedHoursAgo(deck, HOURS_2_DAYS);

		String etag = mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
		assertThat(api.secondsSinceLastUse(deck)).isLessThan(JUST_NOW);

		// 브라우저가 저장해 둔 화면을 다시 여는 조회. 본문은 나가지 않지만 덱이 쓰인 것은 같다.
		api.lastUsedHoursAgo(deck, HOURS_2_DAYS);
		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, etag))
			.andExpect(status().isNotModified());
		assertThat(api.secondsSinceLastUse(deck)).isLessThan(JUST_NOW);
	}

	@Test
	void 마지막_사용_시각이_하루보다_오래된_덱에_편집_토큰으로_요청하면_지금으로_바뀐다() throws Exception {
		TestDeck deck = api.createDeck();

		api.lastUsedHoursAgo(deck, HOURS_2_DAYS);
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())).andExpect(status().isOk());
		assertThat(api.secondsSinceLastUse(deck)).as("편집 화면 열기").isLessThan(JUST_NOW);

		api.lastUsedHoursAgo(deck, HOURS_2_DAYS);
		api.addStatement(deck, "오랜만에 고친 장");
		assertThat(api.secondsSinceLastUse(deck)).as("슬라이드 저장").isLessThan(JUST_NOW);

		// 덱의 내용을 읽거나 바꾸지 않는 요청도 편집 토큰으로 왔으면 쓰인 것이다.
		api.lastUsedHoursAgo(deck, HOURS_2_DAYS);
		mockMvc.perform(get("/api/deck/images").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk());
		assertThat(api.secondsSinceLastUse(deck)).as("이미지 목록").isLessThan(JUST_NOW);
	}

	@Test
	void 틀린_토큰으로_온_요청은_어느_덱의_시각도_바꾸지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		api.lastUsedHoursAgo(deck, HOURS_2_DAYS);

		// 공유 토큰은 편집 토큰이 아니다.
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, "Bearer " + deck.shareToken()))
			.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/p/" + deck.editToken())).andExpect(status().isNotFound());

		assertThat(api.secondsSinceLastUse(deck)).isGreaterThan(HOURS_2_DAYS * 3600 - JUST_NOW);
	}

	@Test
	void 그날_이미_기록한_덱은_조회해도_DB에_쓰지_않고_304로_답하는_공유_조회의_SQL은_1개_그대로다() throws Exception {
		QueryCounter queries = new QueryCounter(entityManagerFactory);
		TestDeck deck = api.createDeck();
		String etag = mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
		// 23시간 전에 기록했다. 간격(하루) 안이다.
		api.lastUsedHoursAgo(deck, 23);

		queries.reset();
		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, etag))
			.andExpect(status().isNotModified());
		long withinInterval = queries.statements();
		long recordedSecondsAgo = api.secondsSinceLastUse(deck);

		// 간격이 지난 뒤의 첫 조회는 기록하는 UPDATE 하나가 더 붙고, 그다음 조회부터는 다시 1개다.
		api.lastUsedHoursAgo(deck, 25);
		queries.reset();
		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, etag))
			.andExpect(status().isNotModified());
		long firstOfDay = queries.statements();
		queries.reset();
		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, etag))
			.andExpect(status().isNotModified());
		long secondOfDay = queries.statements();

		System.out.println("공유 조회 304의 SQL 수: 간격 안 %d개, 간격이 지난 뒤 첫 조회 %d개, 그다음 조회 %d개".formatted(withinInterval,
				firstOfDay, secondOfDay));
		assertThat(withinInterval).isEqualTo(1);
		assertThat(recordedSecondsAgo).as("23시간 전 그대로다").isGreaterThan(23 * 3600 - JUST_NOW);
		assertThat(firstOfDay).isEqualTo(2);
		assertThat(secondOfDay).isEqualTo(1);
	}

	@Test
	void 마지막_사용_시각을_기록해도_덱_버전과_공유_조회의_ETag는_그대로다() throws Exception {
		TestDeck deck = api.createDeck();
		api.addStatement(deck, "첫 장");
		// 편집 화면이 덱을 읽어 둔 시점.
		String ifMatch = api.ifMatch(deck);
		String updatedAt = jdbcTemplate.queryForObject("SELECT updated_at FROM deck WHERE id = ?", String.class,
				deck.id());
		String sharedEtag = mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
		api.lastUsedHoursAgo(deck, HOURS_2_DAYS);

		// 기록이 일어나는 조회. 같은 ETag라서 304다.
		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, sharedEtag))
			.andExpect(status().isNotModified());

		assertThat(api.secondsSinceLastUse(deck)).isLessThan(JUST_NOW);
		assertThat(api.ifMatch(deck)).isEqualTo(ifMatch);
		assertThat(jdbcTemplate.queryForObject("SELECT updated_at FROM deck WHERE id = ?", String.class, deck.id()))
			.as("수정 시각도 그대로다")
			.isEqualTo(updatedAt);
		// 기록 전에 받은 덱 버전으로 보낸 저장이 412가 되지 않는다.
		mockMvc
			.perform(post("/api/deck/slides").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, ifMatch)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"layout\": \"STATEMENT\", \"content\": {\"text\": \"기록 뒤의 저장\"}}"))
			.andExpect(status().isCreated());
	}

}
