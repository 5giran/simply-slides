package com.simplyslides;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * Issue #21: 다른 테스트는 예약을 끄고 정리를 직접 부른다. 그것만으로는 "운영에서 정말 도는가"를 알 수 없다.
 * 여기서는 예약을 켜고 간격만 짧게 줄여서, 아무도 부르지 않아도 지워지는지 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "app.scheduling.enabled=true", "app.deck.cleanup.interval=200ms" })
@AutoConfigureMockMvc
class CleanupScheduleTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void 예약과_정리가_켜져_있으면_정해진_간격으로_오래_쓰이지_않은_덱이_지워진다() throws Exception {
		DeckApi api = new DeckApi(mockMvc, jdbcTemplate);
		TestDeck old = api.createDeck();
		TestDeck recent = api.createDeck();
		api.lastUsedHoursAgo(old, 200 * 24);

		await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100)).until(() -> !api.deckExists(old));

		assertThat(api.deckExists(recent)).isTrue();
	}

}
