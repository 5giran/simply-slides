package com.simplyslides.common.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.mysql.MySQLContainer;

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * DB가 멈췄을 때의 응답(docs/acceptance.md 9절 "DB가 멈췄을 때").
 * 이 테스트는 MySQL 컨테이너를 실제로 멈춘다. 다른 테스트와 컨테이너를 함께 쓰지 않도록
 * 이름만 다른 설정을 하나 넣어 컨텍스트를 따로 띄우고, 끝나면 버린다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "spring.application.name=database-outage-test")
@AutoConfigureMockMvc
@DirtiesContext
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DatabaseOutageTests {

	// HikariCP는 이 시간 안에 쓴 커넥션을 검사하지 않고 내준다(기본값 500ms).
	private static final Duration POOL_SKIPS_CHECK = Duration.ofMillis(500);

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	MySQLContainer mysql;

	TestDeck deck;

	boolean paused;

	boolean stopped;

	record Timed(MockHttpServletResponse response, Duration took) {
	}

	@BeforeEach
	void createDeck() throws Exception {
		deck = new DeckApi(mockMvc, jdbcTemplate).createDeck();
	}

	// 다음 테스트가 끊긴 커넥션으로 시작하지 않게, DB를 되살리고 조회가 돌아온 것까지 확인한다.
	@AfterEach
	void recover() throws Exception {
		if (paused) {
			unpause();
		}
		if (!stopped) {
			assertRecovers();
		}
	}

	@Test
	@Order(1)
	void 답하지_않는_DB를_조회하면_5초_안에_503이고_돌아오면_다시_200이다() throws Exception {
		Thread.sleep(POOL_SKIPS_CHECK.multipliedBy(2)); // 풀의 커넥션이 모두 쉬고 있던 상태로 만든다.
		pause();

		assertUnavailableWithin(Duration.ofSeconds(5), sharedDeck());

		unpause();
		assertRecovers();
	}

	@Test
	@Order(2)
	void 방금_쓴_커넥션의_쿼리에_답이_없으면_23초_안에_503이다() throws Exception {
		assertThat(send(sharedDeck()).response().getStatus()).isEqualTo(200);
		pause();

		// 답을 10초 기다린 뒤, 드라이버가 TLS 연결을 닫으면서 상대의 종료 신호를 10초 더 기다린다.
		assertUnavailableWithin(Duration.ofSeconds(23), sharedDeck());
	}

	@Test
	@Order(3)
	void 편집_토큰을_확인하다_DB에_닿지_못해도_503이다() throws Exception {
		Thread.sleep(POOL_SKIPS_CHECK.multipliedBy(2));
		pause();

		assertUnavailableWithin(Duration.ofSeconds(5),
				get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()));
	}

	// 방금 쓴 커넥션이 끊겨 있으면 첫 오류는 Spring이 읽기 전용을 설정하다 삼키고,
	// 커넥션을 버린 풀이 그다음에 던지는 "Connection is closed"(SQLSTATE 없음)만 여기까지 온다.
	@Test
	@Order(4)
	void 방금_쓴_커넥션이_끊겨_있어도_503이다() throws Exception {
		try (Connection admin = DriverManager.getConnection(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
				Statement statement = admin.createStatement()) {
			assertThat(send(sharedDeck()).response().getStatus()).isEqualTo(200);
			List<Long> others = new ArrayList<>();
			try (ResultSet rows = statement
				.executeQuery("SELECT id FROM information_schema.processlist WHERE id <> CONNECTION_ID()")) {
				while (rows.next()) {
					others.add(rows.getLong(1));
				}
			}
			for (long id : others) {
				statement.execute("KILL " + id);
			}

			assertUnavailableWithin(Duration.ofSeconds(5), sharedDeck());
		}
	}

	// 멈춘 컨테이너를 다시 켜면 호스트 포트가 바뀌어 앱이 찾지 못한다. 되살리지 않으므로 마지막에 둔다.
	@Test
	@Order(5)
	void 연결을_거부하는_DB를_조회하면_5초_안에_503이고_홈은_200이다() throws Exception {
		mysql.getDockerClient().stopContainerCmd(mysql.getContainerId()).exec();
		stopped = true;

		assertUnavailableWithin(Duration.ofSeconds(5), sharedDeck());
		assertThat(send(get("/")).response().getStatus()).isEqualTo(200);
	}

	private MockHttpServletRequestBuilder sharedDeck() {
		return get("/api/p/{shareToken}", deck.shareToken());
	}

	private void assertUnavailableWithin(Duration limit, MockHttpServletRequestBuilder request) throws Exception {
		Timed result = send(request);

		MockHttpServletResponse response = result.response();
		assertThat(response.getStatus()).isEqualTo(503);
		assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("5");
		assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		assertThat((String) JsonPath.read(response.getContentAsString(), "$.code")).isEqualTo("SERVICE_UNAVAILABLE");
		assertThat(result.took()).isLessThan(limit);
	}

	// 앱을 다시 시작하지 않는다. 풀이 새 커넥션을 만들 때까지 몇 번은 더 실패할 수 있다.
	private void assertRecovers() throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
		int status;
		do {
			status = send(sharedDeck()).response().getStatus();
		}
		while (status != 200 && System.nanoTime() < deadline);
		assertThat(status).isEqualTo(200);
	}

	private Timed send(MockHttpServletRequestBuilder request) throws Exception {
		long begin = System.nanoTime();
		MockHttpServletResponse response = mockMvc.perform(request).andReturn().getResponse();
		return new Timed(response, Duration.ofNanos(System.nanoTime() - begin));
	}

	private void pause() {
		mysql.getDockerClient().pauseContainerCmd(mysql.getContainerId()).exec();
		paused = true;
	}

	private void unpause() {
		mysql.getDockerClient().unpauseContainerCmd(mysql.getContainerId()).exec();
		paused = false;
	}

}
