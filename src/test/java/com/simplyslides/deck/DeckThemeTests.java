package com.simplyslides.deck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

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
import org.springframework.test.web.servlet.ResultActions;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.auth.Tokens;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * Issue #56 완료 조건: 덱의 테마 (docs/acceptance.md 1절 "테마").
 * PDF 쪽 문장(새 작업, 인쇄용 조회, 진짜 크롬이 그린 바탕색)은 PdfApiTests와 PdfRenderTests에 있다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class DeckThemeTests {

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
	void 새로_만든_덱의_테마는_기본_테마_LIGHT다() throws Exception {
		mockMvc
			.perform(post("/api/decks").contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\": \"분기 보고\", \"coverTitle\": \"3분기 성과\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.deck.theme").value("LIGHT"));

		TestDeck deck = api.createDeck();
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.theme").value("LIGHT"));
		mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.theme").value("LIGHT"));
		assertThat(themeInDb(deck.id())).isEqualTo("LIGHT");
	}

	// 마이그레이션 전에 있던 행과 같은 모양: theme 값을 주지 않고 넣는다. 칸의 기본값이 채운다.
	// last_used_at은 기본값이 없는 칸이라(V4) 값을 준다. 테마 칸(V5)보다 먼저 생긴 칸이다.
	@Test
	void 테마_칸이_생기기_전에_만든_덱의_테마도_기본_테마다() throws Exception {
		String editToken = "legacy-edit-" + UUID.randomUUID();
		String shareToken = "legacy-share-" + UUID.randomUUID();
		jdbcTemplate.update("""
				INSERT INTO deck (title, edit_token_hash, share_token_hash, version, created_at, updated_at, last_used_at)
				VALUES ('예전 덱', ?, ?, 7, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
				""", Tokens.sha256Hex(editToken), Tokens.sha256Hex(shareToken));

		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, "Bearer " + editToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.title").value("예전 덱"))
			.andExpect(jsonPath("$.theme").value("LIGHT"))
			// 칸을 더한 것으로는 덱 버전이 바뀌지 않는다(공유 조회의 ETag와 만들어 둔 PDF가 그대로 쓰인다).
			.andExpect(jsonPath("$.version").value(7));
		mockMvc.perform(get("/api/p/" + shareToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.theme").value("LIGHT"));
	}

	@Test
	void 테마를_DARK로_바꾸면_200이고_편집_조회와_공유_조회가_DARK를_돌려준다() throws Exception {
		TestDeck deck = api.createDeck();

		patchDeck(deck, "\"0\"", "{\"theme\": \"DARK\"}").andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
			.andExpect(jsonPath("$.theme").value("DARK"))
			.andExpect(jsonPath("$.version").value(1))
			// 보내지 않은 제목은 응답에 없다.
			.andExpect(jsonPath("$.title").doesNotExist());

		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(jsonPath("$.theme").value("DARK"));
		mockMvc.perform(get("/api/p/" + deck.shareToken())).andExpect(jsonPath("$.theme").value("DARK"));
		assertThat(themeInDb(deck.id())).isEqualTo("DARK");
	}

	@Test
	void 목록에_없는_테마_값은_400_VALIDATION_FAILED이고_덱의_테마와_버전은_그대로다() throws Exception {
		TestDeck deck = api.createDeck();

		// 없는 이름, 소문자(대소문자를 구분한다), 빈 글자, 색 값
		for (String unknown : new String[] { "PURPLE", "dark", "", "#000000" }) {
			patchDeck(deck, "\"0\"", "{\"theme\": \"%s\"}".formatted(unknown)).andExpect(status().isBadRequest())
				.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
				.andExpect(jsonPath("$.violations[0].field").value("theme"))
				.andExpect(jsonPath("$.violations[0].reason").value("UNKNOWN"))
				// 이유: 받는 값을 알려 준다.
				.andExpect(jsonPath("$.detail").value(allOf(containsString("LIGHT"), containsString("DARK"))));
		}

		assertThat(themeInDb(deck.id())).isEqualTo("LIGHT");
		assertThat(api.version(deck)).isZero();
	}

	// 제목과 함께 보낸 테마가 틀리면 제목도 바뀌지 않는다(일부만 저장하지 않는다).
	@Test
	void 틀린_테마와_함께_보낸_제목은_저장되지_않는다() throws Exception {
		TestDeck deck = api.createDeck();

		patchDeck(deck, "\"0\"", "{\"title\": \"바꾼 제목\", \"theme\": \"PURPLE\"}").andExpect(status().isBadRequest());

		assertThat(titleInDb(deck.id())).isEqualTo("분기 보고");
		assertThat(api.version(deck)).isZero();
	}

	@Test
	void 테마만_보내면_덱_제목은_그대로이고_제목만_보내면_테마는_그대로다() throws Exception {
		TestDeck deck = api.createDeck();

		patchDeck(deck, "\"0\"", "{\"theme\": \"DARK\"}").andExpect(status().isOk());
		assertThat(titleInDb(deck.id())).isEqualTo("분기 보고");

		patchDeck(deck, "\"1\"", "{\"title\": \"바꾼 제목\"}").andExpect(status().isOk())
			.andExpect(jsonPath("$.title").value("바꾼 제목"))
			.andExpect(jsonPath("$.version").value(2))
			.andExpect(jsonPath("$.theme").doesNotExist());
		assertThat(themeInDb(deck.id())).isEqualTo("DARK");
		assertThat(titleInDb(deck.id())).isEqualTo("바꾼 제목");
	}

	@Test
	void 제목과_테마를_함께_보내면_둘_다_바뀌고_덱_버전은_한_번만_오른다() throws Exception {
		TestDeck deck = api.createDeck();

		patchDeck(deck, "\"0\"", "{\"title\": \"바꾼 제목\", \"theme\": \"DARK\"}").andExpect(status().isOk())
			.andExpect(jsonPath("$.title").value("바꾼 제목"))
			.andExpect(jsonPath("$.theme").value("DARK"))
			.andExpect(jsonPath("$.version").value(1));

		assertThat(titleInDb(deck.id())).isEqualTo("바꾼 제목");
		assertThat(themeInDb(deck.id())).isEqualTo("DARK");
		assertThat(api.version(deck)).isEqualTo(1);
	}

	@Test
	void 제목과_테마가_둘_다_없으면_400이고_덱_버전은_그대로다() throws Exception {
		TestDeck deck = api.createDeck();

		for (String empty : new String[] { "{}", "{\"title\": null, \"theme\": null}" }) {
			patchDeck(deck, "\"0\"", empty).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
		}

		assertThat(api.version(deck)).isZero();
	}

	// 제목은 보내지 않아도 되지만, 보냈으면 전과 같이 빈 글자와 200자 초과를 받지 않는다.
	@Test
	void 제목을_보냈는데_비어_있거나_너무_길면_400이다() throws Exception {
		TestDeck deck = api.createDeck();

		patchDeck(deck, "\"0\"", "{\"title\": \"  \", \"theme\": \"DARK\"}").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
			.andExpect(jsonPath("$.violations[0].field").value("title"))
			.andExpect(jsonPath("$.violations[0].reason").value("REQUIRED"));
		patchDeck(deck, "\"0\"", "{\"title\": \"%s\"}".formatted("가".repeat(201))).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.violations[0].field").value("title"))
			.andExpect(jsonPath("$.violations[0].reason").value("TOO_LONG"));

		assertThat(themeInDb(deck.id())).isEqualTo("LIGHT");
		assertThat(api.version(deck)).isZero();
	}

	@Test
	void 테마를_바꾸면_덱_버전이_1_오르고_예전_ETag로_공유_조회를_하면_200과_새_ETag와_바뀐_테마가_온다() throws Exception {
		TestDeck deck = api.createDeck();
		String oldEtag = shareEtag(deck);
		// 바꾸기 전에는 예전 ETag로 304다.
		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, oldEtag))
			.andExpect(status().isNotModified());

		patchDeck(deck, api.ifMatch(deck), "{\"theme\": \"DARK\"}").andExpect(status().isOk());

		assertThat(api.version(deck)).isEqualTo(1);
		String newEtag = mockMvc
			.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, oldEtag))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.theme").value("DARK"))
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
		assertThat(newEtag).isNotNull().isNotEqualTo(oldEtag);
	}

	// 테마 바꾸기도 다른 수정과 같은 줄에 선다. 다른 곳에서 먼저 고쳤으면 412이고 테마는 바뀌지 않는다.
	@Test
	void 테마를_바꿀_때_If_Match가_없으면_428이고_덱_버전이_다르면_412다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc
			.perform(patch("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"theme\": \"DARK\"}"))
			.andExpect(status().isPreconditionRequired())
			.andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
		api.addStatement(deck, "다른 탭에서 더한 장");
		patchDeck(deck, "\"0\"", "{\"theme\": \"DARK\"}").andExpect(status().isPreconditionFailed())
			.andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

		assertThat(themeInDb(deck.id())).isEqualTo("LIGHT");
	}

	private ResultActions patchDeck(TestDeck deck, String ifMatch, String body) throws Exception {
		return mockMvc.perform(patch("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.header(HttpHeaders.IF_MATCH, ifMatch)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	private String shareEtag(TestDeck deck) throws Exception {
		return mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
	}

	private String themeInDb(long deckId) {
		return jdbcTemplate.queryForObject("SELECT theme FROM deck WHERE id = ?", String.class, deckId);
	}

	private String titleInDb(long deckId) {
		return jdbcTemplate.queryForObject("SELECT title FROM deck WHERE id = ?", String.class, deckId);
	}

}
