package com.simplyslides.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.FakeLlm;
import com.simplyslides.support.FakeLlmConfiguration;

/**
 * 하루 횟수를 세는 Redis에 닿지 못할 때 (docs/acceptance.md 10절).
 * 앱이 쓰는 Redis 연결을 아무도 듣지 않는 포트로 바꾼다. 연결이 실제로 거절된다.
 */
@Import({ TestcontainersConfiguration.class, FakeLlmConfiguration.class, DraftRedisDownTests.DeadRedisConfiguration.class })
@SpringBootTest
@AutoConfigureMockMvc
class DraftRedisDownTests {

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
	FakeLlm llm;

	@Test
	void Redis에_닿지_못하면_LLM을_부르지_않고_503_DRAFT_UNAVAILABLE이며_빈_덱_만들기는_그대로_동작한다() throws Exception {
		llm.reset();

		for (int i = 0; i < 3; i++) {
			mockMvc.perform(post("/api/decks/draft").contentType(MediaType.APPLICATION_JSON).content("{\"memo\": \"메모\"}"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("DRAFT_UNAVAILABLE"))
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "10"));
		}

		// 세지 못한 요청은 LLM까지 가지 않는다. 자리(2개)도 돌려주었다(3번을 모두 같은 이유로 거절했다).
		assertThat(llm.calls()).isEmpty();
		// 1분 단위 요청 횟수 제한은 Redis가 없으면 통과시키므로 빈 덱 만들기는 된다.
		mockMvc
			.perform(post("/api/decks").contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\": \"분기 보고\", \"coverTitle\": \"3분기 성과\"}"))
			.andExpect(status().isCreated());
	}

}
