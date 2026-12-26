package com.simplyslides.polish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.FakeLlm;
import com.simplyslides.support.FakeLlm.Reply;
import com.simplyslides.support.FakeLlmConfiguration;
import com.simplyslides.support.MutableClock;

/**
 * Issue #71 완료 조건: 글 다듬기의 하루 횟수 (docs/acceptance.md 12절, 숫자는 0절).
 * 다른 테스트는 횟수를 풀어 두고 돈다. 여기서는 IP 하나의 횟수를 운영과 같은 20번으로 되돌리고, 서비스 전체는 23번으로 줄인다
 * (1,000번을 실제로 채우지 않으려는 것이다. 세는 방법은 같다). 메모 초안의 횟수도 운영과 같은 5번으로 되돌려, 두 통이 따로인지 본다.
 * 시간은 테스트용 시계로 돌린다. 테스트끼리 횟수가 섞이지 않게 테스트마다 다른 날짜와 새 IP를 쓴다.
 */
@Import({ TestcontainersConfiguration.class, FakeLlmConfiguration.class, PolishQuotaTests.ClockConfiguration.class })
@SpringBootTest(properties = { "app.polish.daily-limit-per-ip=20", "app.polish.daily-limit-total=23",
		"app.draft.daily-limit-per-ip=5" })
@AutoConfigureMockMvc
class PolishQuotaTests {

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {

		// 앱의 시계 대신 이 시계가 주입된다.
		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(Instant.parse("2032-03-01T00:00:00Z"));
		}

	}

	static final String TEXT = "3분기 매출은 작년 같은 분기보다 42% 늘었고 해지율은 절반으로 줄었습니다";

	static final String SHORTENED = "{\"texts\": [\"3분기 매출 42% 증가\"]}";

	static final AtomicInteger nextIp = new AtomicInteger();

	static final AtomicInteger nextDay = new AtomicInteger();

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	FakeLlm llm;

	@Autowired
	MutableClock clock;

	TestDeck deck;

	long slideId;

	long shortSlideId;

	@BeforeEach
	void setUp() throws Exception {
		// 테스트마다 다른 날의 한국 시간 23시 30분(UTC 14시 30분)에서 시작한다. 자정까지 30분 남았다.
		clock.set(Instant.parse("2032-03-01T14:30:00Z").plus(Duration.ofDays(nextDay.getAndIncrement())));
		answerBoth();
		DeckApi deckApi = new DeckApi(mockMvc, jdbcTemplate);
		deck = deckApi.createDeck();
		slideId = deckApi.addStatement(deck, TEXT);
		shortSlideId = deckApi.addStatement(deck, "짧은 글");
	}

	@Test
	void 같은_IP는_하루에_20번까지_다듬을_수_있고_21번째는_429이며_다음_날에는_다시_된다() throws Exception {
		String ip = newIp();
		for (int i = 1; i <= 20; i++) {
			polish(ip).andExpect(status().isOk());
		}

		polish(ip).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
			// 한국 시간 자정까지 남은 시간(30분)
			.andExpect(header().string(HttpHeaders.RETRY_AFTER, "1800"));
		// 막힌 요청은 LLM을 부르지 않았다.
		assertThat(llm.calls()).hasSize(20);
		// 다른 IP는 영향을 받지 않는다.
		polish(newIp()).andExpect(status().isOk());

		// 31분 뒤(다음 날 0시 1분)에는 다시 된다.
		clock.advance(Duration.ofMinutes(31));
		polish(ip).andExpect(status().isOk());
	}

	@Test
	void 메모_초안의_횟수와_따로_센다() throws Exception {
		// 다듬기의 횟수를 다 쓴 IP도 초안은 만들 수 있다.
		String polished = newIp();
		for (int i = 1; i <= 20; i++) {
			polish(polished).andExpect(status().isOk());
		}
		polish(polished).andExpect(status().isTooManyRequests());
		draft(polished).andExpect(status().isCreated());

		// 초안의 횟수를 다 쓴 IP도 다듬기는 쓸 수 있다.
		String drafted = newIp();
		for (int i = 1; i <= 5; i++) {
			draft(drafted).andExpect(status().isCreated());
		}
		draft(drafted).andExpect(status().isTooManyRequests());
		polish(drafted).andExpect(status().isOk());
	}

	@Test
	void 서비스_전체_횟수를_넘으면_503_POLISH_DAILY_LIMIT이고_거절된_요청은_횟수에_들어가지_않는다() throws Exception {
		String first = newIp();
		String second = newIp();
		// 첫 IP가 20번을 쓴다(전체 20번).
		for (int i = 1; i <= 20; i++) {
			polish(first).andExpect(status().isOk());
		}
		// 거절되는 요청들: IP의 횟수를 넘은 요청, 다듬을 수 없는 장. 전체 횟수에 들어갔다면 아래의 3번이 다 통과하지 못한다.
		for (int i = 1; i <= 4; i++) {
			polish(first).andExpect(status().isTooManyRequests());
			polish(second, shortSlideId).andExpect(status().isBadRequest());
		}
		// LLM이 실패한 요청은 센다(LLM을 실제로 불렀다).
		llm.replies(Reply.error(500));
		polish(second).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("POLISH_UNAVAILABLE"));
		answerBoth();
		polish(second).andExpect(status().isOk());
		polish(second).andExpect(status().isOk());
		// 여기까지 전체 23번(20 + 3)이다.

		String third = newIp();
		polish(third).andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("POLISH_DAILY_LIMIT"))
			.andExpect(header().string(HttpHeaders.RETRY_AFTER, "1800"));
		// 전체 횟수에 걸린 요청은 LLM을 부르지 않았다.
		assertThat(llm.calls()).hasSize(2);
		// 다듬기가 마감돼도 메모 초안은 만들 수 있다(통이 다르다).
		draft(third).andExpect(status().isCreated());

		// 다음 날에는 다시 된다.
		clock.advance(Duration.ofMinutes(31));
		polish(third).andExpect(status().isOk());
	}

	// 가짜 LLM을 처음 상태로 돌리고, 초안 요청에는 초안을, 다듬기 요청에는 다듬은 글을 주게 한다.
	private void answerBoth() {
		llm.reset();
		llm.replies(call -> Reply.content(call.body().contains("\"texts\"") ? SHORTENED : FakeLlm.VALID_DRAFT));
	}

	private ResultActions polish(String ip) throws Exception {
		return polish(ip, slideId);
	}

	private ResultActions polish(String ip, long targetSlideId) throws Exception {
		return mockMvc.perform(post("/api/deck/slides/{slideId}/polish", targetSlideId)
			.header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.with(request -> {
				request.setRemoteAddr(ip);
				return request;
			}));
	}

	private ResultActions draft(String ip) throws Exception {
		return mockMvc.perform(post("/api/decks/draft").contentType(MediaType.APPLICATION_JSON)
			.content("{\"memo\": \"3분기 매출은 작년 같은 분기보다 42% 늘었다.\"}")
			.with(request -> {
				request.setRemoteAddr(ip);
				return request;
			}));
	}

	// 테스트마다 다른 IP
	private static String newIp() {
		return "203.0.113." + nextIp.incrementAndGet();
	}

}
