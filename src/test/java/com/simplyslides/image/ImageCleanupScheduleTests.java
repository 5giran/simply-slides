package com.simplyslides.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * 다른 테스트는 예약을 끄고 정리를 직접 부른다. 그것만으로는 "운영에서 정말 도는가"를 알 수 없다.
 * 여기서는 예약을 켜고 간격만 짧게 줄여서, 아무도 부르지 않아도 지워지는지 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "app.scheduling.enabled=true", "app.image.cleanup.interval=200ms",
		"management.endpoints.web.exposure.include=scheduledtasks" })
@AutoConfigureMockMvc
class ImageCleanupScheduleTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void 예약이_켜져_있으면_정해진_간격으로_정리가_돈다() throws Exception {
		DeckApi api = new DeckApi(mockMvc, jdbcTemplate);
		TestDeck deck = api.createDeck();
		long failed = api.insertDeckImage(deck.id(), null, "FAILED");
		long recent = api.insertDeckImage(deck.id(), null, "FAILED");
		jdbcTemplate.update("UPDATE deck_image SET status_changed_at = UTC_TIMESTAMP(6) - INTERVAL 2 HOUR WHERE id = ?",
				failed);

		await().atMost(Duration.ofSeconds(10))
			.pollInterval(Duration.ofMillis(100))
			.until(() -> api.count("deck_image", deck.id()) == 1);

		assertThat(jdbcTemplate.queryForObject("SELECT id FROM deck_image WHERE deck_id = ?", Long.class, deck.id()))
			.isEqualTo(recent);
	}

	// 정리는 지운 것이 있을 때만 로그를 남긴다. 운영에서 "돌고 있나"는 관리 포트의 scheduledtasks로 본다.
	@Test
	void 운영에서_scheduledtasks로_정리의_마지막_실행_시각과_결과를_볼_수_있다() throws Exception {
		ResourcePropertySource prod = new ResourcePropertySource(new ClassPathResource("application-prod.properties"));
		assertThat(String.valueOf(prod.getProperty("management.endpoints.web.exposure.include")).split(","))
			.contains("scheduledtasks");

		String cleanupJob = "$.fixedDelay[?(@.runnable.target == '" + ImageCleanupJob.class.getName() + ".run')]";
		await().atMost(Duration.ofSeconds(10))
			.pollInterval(Duration.ofMillis(100))
			.untilAsserted(() -> mockMvc.perform(get("/actuator/scheduledtasks"))
				.andExpect(status().isOk())
				.andExpect(jsonPath(cleanupJob + ".interval").value(hasItem(200)))
				.andExpect(jsonPath(cleanupJob + ".lastExecution.time").value(hasSize(1)))
				.andExpect(jsonPath(cleanupJob + ".lastExecution.status").value(hasItem("SUCCESS"))));
	}

	// Spring을 띄우지 않고 확인한다. 테스트 설정이 덮어쓰기 전의, 운영에 나가는 파일을 읽는다.
	@Test
	void 배포되는_기본값은_10분마다_FAILED는_1시간_뒤_UPLOADING은_유효_시간에_10분을_더한_뒤_한_번에_500건이다() throws Exception {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().addLast(new ResourcePropertySource(new ClassPathResource("application.properties")));
		Binder binder = Binder.get(environment);

		ImageProperties.Cleanup cleanup = binder.bind("app.image.cleanup", ImageProperties.Cleanup.class).get();

		assertThat(binder.bind("app.image.cleanup.interval", Duration.class).get()).isEqualTo(Duration.ofMinutes(10));
		assertThat(cleanup.failedAfter()).isEqualTo(Duration.ofHours(1));
		assertThat(cleanup.uploadingGrace()).isEqualTo(Duration.ofMinutes(10));
		assertThat(cleanup.batchSize()).isEqualTo(500);
		// 예약이 꺼진 채로 배포되지 않는다. 끄는 설정은 테스트 설정(src/test/resources/config)에만 있다.
		assertThat(environment.getProperty("app.scheduling.enabled")).isNull();
	}

}
