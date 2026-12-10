package com.simplyslides.deck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * Issue #7 완료 조건 중 동시 수정 (docs/acceptance.md 2절 "동시 수정").
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ConcurrentEditTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	DeckApi api;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
	}

	@Test
	void 수정_요청에_If_Match가_없으면_428_PRECONDITION_REQUIRED다() throws Exception {
		TestDeck deck = api.createDeck();
		long slideId = api.addStatement(deck, "문장");
		String statement = "{\"layout\": \"STATEMENT\", \"content\": {\"text\": \"문장\"}}";

		long imageId = api.insertReadyImage(deck.id(), 1600, 900);

		// 덱이나 슬라이드를 바꾸는 요청 전부. 덱 이미지 삭제도 덱 버전을 올린다.
		List<MockHttpServletRequestBuilder> edits = List.of(patch("/api/deck").content("{\"title\": \"바꾼 제목\"}"),
				delete("/api/deck"), post("/api/deck/slides").content(statement),
				put("/api/deck/slides/" + slideId).content(statement), delete("/api/deck/slides/" + slideId),
				put("/api/deck/slides/" + slideId + "/position").content("{\"position\": 1}"),
				delete("/api/deck/images/" + imageId));
		for (MockHttpServletRequestBuilder edit : edits) {
			mockMvc
				.perform(edit.header(HttpHeaders.AUTHORIZATION, deck.bearer()).contentType(MediaType.APPLICATION_JSON))
				.andExpect(status().isPreconditionRequired())
				.andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
		}

		assertThat(api.version(deck)).isEqualTo(1);
		assertThat(api.count("deck_image", deck.id())).isEqualTo(1);
	}

	// CDN은 응답을 압축하면서 ETag를 약한 표시로 바꾼다("3" → W/"3"). 브라우저는 받은 값을 그대로 If-Match로 돌려보낸다.
	@Test
	void If_Match의_덱_버전에_약한_표시가_붙어_있어도_같은_버전이면_수정되고_다른_버전이면_412다() throws Exception {
		TestDeck deck = api.createDeck();
		String statement = "{\"layout\": \"STATEMENT\", \"content\": {\"text\": \"문장\"}}";
		String weak = "W/" + api.ifMatch(deck);

		mockMvc
			.perform(post("/api/deck/slides").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, weak)
				.contentType(MediaType.APPLICATION_JSON)
				.content(statement))
			.andExpect(status().isCreated());

		// 방금 수정으로 버전이 올랐다. 예전 버전은 약한 표시가 있어도 맞지 않는다.
		mockMvc
			.perform(post("/api/deck/slides").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, weak)
				.contentType(MediaType.APPLICATION_JSON)
				.content(statement))
			.andExpect(status().isPreconditionFailed())
			.andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
		assertThat(api.count("slide", deck.id())).isEqualTo(3);
	}

	@Test
	void 같은_덱_버전으로_수정_요청_두_개를_차례로_보내면_첫_번째는_200이고_두_번째는_412_VERSION_CONFLICT다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc.perform(rename(deck, "\"0\"", "첫 번째 저장")).andExpect(status().isOk());
		mockMvc.perform(rename(deck, "\"0\"", "두 번째 저장"))
			.andExpect(status().isPreconditionFailed())
			.andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

		// 나중 저장이 앞의 저장을 덮어쓰지 않았다.
		assertThat(jdbcTemplate.queryForObject("SELECT title FROM deck WHERE id = ?", String.class, deck.id()))
			.isEqualTo("첫 번째 저장");
		assertThat(api.version(deck)).isEqualTo(1);
	}

	@Test
	void 성공한_수정_응답의_ETag는_덱_버전이_1_오른_값이다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc.perform(rename(deck, "\"0\"", "제목 1")).andExpect(header().string(HttpHeaders.ETAG, "\"1\""));
		mockMvc
			.perform(post("/api/deck/slides").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, "\"1\"")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"layout\": \"STATEMENT\", \"content\": {\"text\": \"문장\"}}"))
			.andExpect(status().isCreated())
			.andExpect(header().string(HttpHeaders.ETAG, "\"2\""));

		// 받은 ETag가 곧 다음 조회의 ETag이자 다음 수정의 If-Match다.
		assertThat(api.etag(deck)).isEqualTo("\"2\"");
	}

	@Test
	void 같은_덱_버전으로_순서_변경_두_개를_동시에_보내면_정확히_하나만_성공하고_순서에_중복이나_빈틈이_없다() throws Exception {
		// 요청 두 개가 실제로 겹치는 것은 타이밍에 달려 있어서 여러 번 되풀이한다.
		int rounds = 20;
		try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
			for (int round = 0; round < rounds; round++) {
				TestDeck deck = api.createDeck();
				long a = api.addStatement(deck, "A");
				api.addStatement(deck, "B");
				long c = api.addStatement(deck, "C");
				String ifMatch = api.ifMatch(deck);
				// 두 스레드가 모두 준비되면 함께 출발한다.
				CyclicBarrier start = new CyclicBarrier(2);

				// [앞, A, B, C, 뒤]에서 한쪽은 A를 3번으로, 다른 쪽은 C를 1번으로. 둘 다 반영되면 순서가 깨진다.
				Future<Integer> moveA = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return move(deck, ifMatch, a, 3);
				});
				Future<Integer> moveC = threads.submit(() -> {
					start.await(5, TimeUnit.SECONDS);
					return move(deck, ifMatch, c, 1);
				});

				assertThat(List.of(moveA.get(10, TimeUnit.SECONDS), moveC.get(10, TimeUnit.SECONDS)))
					.as("%d번째 시도", round + 1)
					.containsExactlyInAnyOrder(200, 412);
				assertThat(api.positions(deck)).containsExactly(0, 1, 2, 3, 4);
				assertThat(api.version(deck)).isEqualTo(Long.parseLong(ifMatch.replace("\"", "")) + 1);
			}
		}
	}

	// 이미지 처리는 백그라운드에서 끝난다. 그때 버전이 오르면 편집 중이던 사용자의 다음 저장이 412로 실패한다.
	@Test
	void 덱_이미지의_처리가_끝나도_덱_버전은_바뀌지_않아서_편집_중_저장이_412로_실패하지_않는다() throws Exception {
		TestDeck deck = api.createDeck();
		long imageId = api.insertDeckImage(deck.id(), null, "PROCESSING");
		String etagWhileEditing = api.etag(deck);

		// 처리 완료: 파일이 이어지고 상태가 READY가 된다(이미지 기능이 할 일을 행으로 직접 흉내 낸다).
		long fileId = api.insertImageFile(1600, 900);
		jdbcTemplate.update("""
				UPDATE deck_image SET image_file_id = ?, status = 'READY', status_changed_at = UTC_TIMESTAMP(6)
				WHERE id = ?
				""", fileId, imageId);

		assertThat(api.etag(deck)).isEqualTo(etagWhileEditing);
		mockMvc.perform(rename(deck, etagWhileEditing, "처리 중에 고친 제목")).andExpect(status().isOk());
	}

	private MockHttpServletRequestBuilder rename(TestDeck deck, String ifMatch, String title) {
		return patch("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.header(HttpHeaders.IF_MATCH, ifMatch)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"title\": \"" + title + "\"}");
	}

	private int move(TestDeck deck, String ifMatch, long slideId, int position) throws Exception {
		return mockMvc
			.perform(put("/api/deck/slides/" + slideId + "/position").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, ifMatch)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"position\": " + position + "}"))
			.andReturn()
			.getResponse()
			.getStatus();
	}

}
