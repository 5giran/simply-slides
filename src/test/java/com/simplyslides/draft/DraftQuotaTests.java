package com.simplyslides.draft;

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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.FakeLlm;
import com.simplyslides.support.FakeLlm.Reply;
import com.simplyslides.support.FakeLlmConfiguration;
import com.simplyslides.support.MutableClock;

/**
 * Issue #74 완료 조건: 메모 초안의 하루 횟수 (docs/acceptance.md 10절, 숫자는 0절).
 * 다른 테스트는 횟수를 풀어 두고 돈다. 여기서는 IP 하나의 횟수를 운영과 같은 5번으로 되돌리고, 서비스 전체는 8번으로 줄인다
 * (200번을 실제로 채우지 않으려는 것이다. 세는 방법은 같다).
 * 시간은 테스트용 시계로 돌린다. 테스트끼리 횟수가 섞이지 않게 테스트마다 다른 날짜와 새 IP를 쓴다.
 */
@Import({ TestcontainersConfiguration.class, FakeLlmConfiguration.class, DraftQuotaTests.ClockConfiguration.class })
@SpringBootTest(properties = { "app.draft.daily-limit-per-ip=5", "app.draft.daily-limit-total=8" })
@AutoConfigureMockMvc
class DraftQuotaTests {

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {

		// 앱의 시계 대신 이 시계가 주입된다.
		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(Instant.parse("2031-03-01T00:00:00Z"));
		}

	}

	static final AtomicInteger nextIp = new AtomicInteger();

	static final AtomicInteger nextDay = new AtomicInteger();

	@Autowired
	MockMvc mockMvc;

	@Autowired
	FakeLlm llm;

	@Autowired
	MutableClock clock;

	@BeforeEach
	void setUp() {
		llm.reset();
		// 테스트마다 다른 날의 한국 시간 23시 30분(UTC 14시 30분)에서 시작한다. 자정까지 30분 남았다.
		clock.set(Instant.parse("2031-03-01T14:30:00Z").plus(Duration.ofDays(nextDay.getAndIncrement())));
	}

	@Test
	void 같은_IP는_하루에_5번까지_만들_수_있고_6번째는_429이며_다음_날에는_다시_된다() throws Exception {
		String ip = newIp();
		for (int i = 1; i <= 5; i++) {
			draft(ip).andExpect(status().isCreated());
		}

		draft(ip).andExpect(status().isTooManyRequests())
			.andExpect(jsonPath("$.code").value("RATE_LIMITED"))
			// 한국 시간 자정까지 남은 시간(30분)
			.andExpect(header().string(HttpHeaders.RETRY_AFTER, "1800"));
		// 막힌 요청은 LLM을 부르지 않았다.
		assertThat(llm.calls()).hasSize(5);

		// 29분 뒤(23시 59분)에도 막힌다. 다시 2분 뒤(다음 날 0시 1분)에는 된다. UTC로는 같은 날짜다: 하루는 한국 시간으로 바뀐다.
		clock.advance(Duration.ofMinutes(29));
		draft(ip).andExpect(status().isTooManyRequests()).andExpect(header().string(HttpHeaders.RETRY_AFTER, "60"));
		clock.advance(Duration.ofMinutes(2));
		draft(ip).andExpect(status().isCreated());
	}

	@Test
	void 다른_IP는_영향을_받지_않는다() throws Exception {
		String busy = newIp();
		String other = newIp();
		for (int i = 1; i <= 5; i++) {
			draft(busy).andExpect(status().isCreated());
		}
		draft(busy).andExpect(status().isTooManyRequests());

		draft(other).andExpect(status().isCreated());
	}

	@Test
	void 서비스_전체_횟수를_넘으면_503_DRAFT_DAILY_LIMIT이고_거절된_요청은_횟수에_들어가지_않는다() throws Exception {
		String first = newIp();
		String second = newIp();
		// 첫 IP가 5번을 쓴다(전체 5번).
		for (int i = 1; i <= 5; i++) {
			draft(first).andExpect(status().isCreated());
		}
		// 거절되는 요청들: IP의 횟수를 넘은 요청, 메모가 빈 요청. 전체 횟수에 들어갔다면 아래의 3번이 다 통과하지 못한다.
		for (int i = 1; i <= 4; i++) {
			draft(first).andExpect(status().isTooManyRequests());
			draft(second, "").andExpect(status().isBadRequest());
		}
		// LLM이 실패한 요청은 센다(LLM을 실제로 불렀다).
		llm.replies(Reply.error(500));
		draft(second).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("DRAFT_UNAVAILABLE"));
		llm.reset();
		draft(second).andExpect(status().isCreated());
		draft(second).andExpect(status().isCreated());
		// 여기까지 전체 8번(5 + 3)이다.

		String third = newIp();
		draft(third).andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("DRAFT_DAILY_LIMIT"))
			.andExpect(header().string(HttpHeaders.RETRY_AFTER, "1800"));
		// 전체 횟수에 걸린 요청은 LLM을 부르지 않았고, 그 IP의 횟수도 쓰지 않았다.
		assertThat(llm.calls()).hasSize(2);

		// 다음 날에는 다시 된다. 어제 거절된 IP도 5번을 온전히 쓴다.
		clock.advance(Duration.ofMinutes(31));
		for (int i = 1; i <= 5; i++) {
			draft(third).andExpect(status().isCreated());
		}
		draft(third).andExpect(status().isTooManyRequests());
	}

	private ResultActions draft(String ip) throws Exception {
		return draft(ip, "3분기 매출은 작년 같은 분기보다 42% 늘었다.");
	}

	private ResultActions draft(String ip, String memo) throws Exception {
		return mockMvc.perform(post("/api/decks/draft").contentType(MediaType.APPLICATION_JSON)
			.content("{\"memo\": \"" + memo + "\"}")
			.with(request -> {
				request.setRemoteAddr(ip);
				return request;
			}));
	}

	// 테스트마다 다른 IP
	private static String newIp() {
		return "198.51.100." + nextIp.incrementAndGet();
	}

}
