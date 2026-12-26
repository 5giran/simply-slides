package com.simplyslides.polish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.FakeLlm;
import com.simplyslides.support.FakeLlmConfiguration;

/**
 * 하루 횟수를 셀 수 없을 때 (docs/acceptance.md 12절). 횟수가 비용의 상한이라서, 세지 못하면 LLM을 부르지 않는다.
 * 앱이 쓰는 Redis 연결을 아무도 듣지 않는 포트로 바꾼다. 연결이 실제로 거절된다.
 */
@Import({ TestcontainersConfiguration.class, FakeLlmConfiguration.class, PolishRedisDownTests.DeadRedisConfiguration.class })
@SpringBootTest
@AutoConfigureMockMvc
class PolishRedisDownTests {

	@TestConfiguration(proxyBeanMethods = false)
	static class DeadRedisConfiguration {

		// 앱의 StringRedisTemplate 대신 이것이 주입된다(같은 타입의 빈이 있으면 자동 설정은 만들지 않는다).
		@Bean
		StringRedisTemplate stringRedisTemplate() {
			LettuceConnectionFactory deadRedis = new LettuceConnectionFactory("127.0.0.1", 1);
			deadRedis.afterPropertiesSet();
			deadRedis.start();
			return new StringRedisTemplate(deadRedis);
		}

	}

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	FakeLlm llm;

	@Test
	void Redis에_닿지_못하면_LLM을_부르지_않고_503_POLISH_UNAVAILABLE이며_장을_고치는_기능은_그대로_동작한다() throws Exception {
		llm.reset();
		DeckApi deckApi = new DeckApi(mockMvc, jdbcTemplate);
		TestDeck deck = deckApi.createDeck();
		long slideId = deckApi.addStatement(deck, "3분기 매출은 작년 같은 분기보다 42% 늘었고 해지율은 절반으로 줄었습니다");

		for (int i = 0; i < 3; i++) {
			mockMvc.perform(post("/api/deck/slides/{slideId}/polish", slideId).header(HttpHeaders.AUTHORIZATION, deck.bearer()))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("POLISH_UNAVAILABLE"))
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "10"));
		}

		// 세지 못한 요청은 LLM까지 가지 않는다. 자리(2개)도 돌려주었다(3번을 모두 같은 이유로 거절했다).
		assertThat(llm.calls()).isEmpty();
		mockMvc
			.perform(put("/api/deck/slides/{slideId}", slideId).header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, deckApi.ifMatch(deck))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"layout\": \"STATEMENT\", \"content\": {\"text\": \"직접 고친 글\"}}"))
			.andExpect(status().isOk());
	}

}
