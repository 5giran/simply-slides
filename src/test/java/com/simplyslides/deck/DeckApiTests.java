package com.simplyslides.deck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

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

import com.jayway.jsonpath.JsonPath;
import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.auth.Tokens;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * Issue #5 완료 조건: 덱 생성·조회와 토큰 인증 (docs/acceptance.md 1절).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class DeckApiTests {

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
	void 덱을_만들면_201과_토큰_원문이_한_번_내려가고_DB에는_SHA_256_해시만_저장된다() throws Exception {
		String body = mockMvc
			.perform(post("/api/decks").contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\": \"분기 보고\", \"coverTitle\": \"3분기 성과\"}"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.editToken").isString())
			.andExpect(jsonPath("$.shareToken").isString())
			.andReturn()
			.getResponse()
			.getContentAsString();
		String editToken = JsonPath.read(body, "$.editToken");
		String shareToken = JsonPath.read(body, "$.shareToken");

		// DB에는 해시만 있다: 해시로 찾으면 한 행이 나오고, 그 행 어디에도 원문은 없다.
		Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM deck WHERE edit_token_hash = ?",
				Tokens.sha256Hex(editToken));
		assertThat(row.get("share_token_hash")).isEqualTo(Tokens.sha256Hex(shareToken));
		assertThat(row.values()).doesNotContain(editToken, shareToken);

		// 원문은 생성 응답에만 있다: 이후 조회 응답에는 토큰도 해시도 없다.
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, "Bearer " + editToken))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString(editToken))))
			.andExpect(content().string(not(containsString(shareToken))))
			.andExpect(content().string(not(containsString(Tokens.sha256Hex(editToken)))))
			.andExpect(content().string(not(containsString(Tokens.sha256Hex(shareToken)))));
	}

	@Test
	void 새_덱은_앞표지와_뒷표지_두_장을_가지고_제목이_요청한_값이다() throws Exception {
		TestDeck deck = api.createDeck("분기 보고", "3분기 성과");

		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
			.andExpect(jsonPath("$.title").value("분기 보고"))
			.andExpect(jsonPath("$.slides.length()").value(2))
			.andExpect(jsonPath("$.slides[0].position").value(0))
			.andExpect(jsonPath("$.slides[0].layout").value("FRONT_COVER"))
			.andExpect(jsonPath("$.slides[0].content.title").value("3분기 성과"))
			.andExpect(jsonPath("$.slides[1].position").value(1))
			.andExpect(jsonPath("$.slides[1].layout").value("BACK_COVER"));
	}

	@Test
	void 편집_토큰_없이_덱을_조회하면_401_INVALID_TOKEN이다() throws Exception {
		mockMvc.perform(get("/api/deck"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
	}

	// Security 필터에서 나가는 401도 컨트롤러 에러와 같은 모양(Problem Details + code)이어야 한다.
	@Test
	void 인증_실패_응답도_Problem_Details_형식이다() throws Exception {
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, "Bearer no-such-token"))
			.andExpect(status().isUnauthorized())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
			.andExpect(jsonPath("$.title").value("Unauthorized"))
			.andExpect(jsonPath("$.status").value(401))
			.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
	}

	@Test
	void 공유_토큰을_편집_토큰_자리에_넣어_수정하면_401이다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc
			.perform(patch("/api/deck").header(HttpHeaders.AUTHORIZATION, "Bearer " + deck.shareToken())
				.header(HttpHeaders.IF_MATCH, "\"0\"")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\": \"바꾼 제목\"}"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));

		assertThat(jdbcTemplate.queryForObject("SELECT title FROM deck WHERE id = ?", String.class, deck.id()))
			.isEqualTo("분기 보고");
	}

	@Test
	void 덱_제목을_바꾸면_200이고_조회하면_바뀌어_있다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc
			.perform(patch("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, "\"0\"")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\": \"바꾼 제목\"}"))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.ETAG, "\"1\""));

		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(jsonPath("$.title").value("바꾼 제목"))
			.andExpect(jsonPath("$.version").value(1));
	}

	@Test
	void 편집_링크를_새로_만들면_예전_토큰은_401이고_새_토큰은_200이다() throws Exception {
		TestDeck deck = api.createDeck();

		String body = mockMvc.perform(post("/api/deck/edit-token").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		String newEditToken = JsonPath.read(body, "$.editToken");

		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, "Bearer " + newEditToken))
			.andExpect(status().isOk());
		// 새 토큰도 해시만 저장된다.
		assertThat(jdbcTemplate.queryForObject("SELECT edit_token_hash FROM deck WHERE id = ?", String.class,
				deck.id()))
			.isEqualTo(Tokens.sha256Hex(newEditToken));
	}

	// Issue #77 완료 조건: 공유 링크 새로 만들기 (docs/acceptance.md 1절).
	@Test
	void 공유_링크를_새로_만들면_예전_공유_토큰은_404이고_새_토큰은_200이다() throws Exception {
		TestDeck deck = api.createDeck();

		String newShareToken = rotateShareToken(deck);

		assertThat(newShareToken).isNotEqualTo(deck.shareToken());
		mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
		mockMvc.perform(get("/api/p/" + newShareToken))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.title").value("분기 보고"));
	}

	@Test
	void 새로_만든_공유_토큰도_DB에는_SHA_256_해시만_저장된다() throws Exception {
		TestDeck deck = api.createDeck();

		String newShareToken = rotateShareToken(deck);

		Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM deck WHERE id = ?", deck.id());
		assertThat(row.get("share_token_hash")).isEqualTo(Tokens.sha256Hex(newShareToken));
		assertThat(row.values()).doesNotContain(newShareToken);
	}

	@Test
	void 공유_링크를_새로_만들어도_덱_버전과_편집_토큰은_그대로다() throws Exception {
		TestDeck deck = api.createDeck();
		String editTokenHash = jdbcTemplate.queryForObject("SELECT edit_token_hash FROM deck WHERE id = ?", String.class,
				deck.id());

		rotateShareToken(deck);

		assertThat(api.version(deck)).isZero();
		assertThat(jdbcTemplate.queryForObject("SELECT edit_token_hash FROM deck WHERE id = ?", String.class,
				deck.id()))
			.isEqualTo(editTokenHash);
		// 열어 둔 편집 화면이 그대로 저장할 수 있다: 같은 편집 토큰, 같은 버전(If-Match).
		mockMvc
			.perform(patch("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, "\"0\"")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\": \"바꾼 제목\"}"))
			.andExpect(status().isOk());
	}

	@Test
	void 편집_토큰_없이_공유_링크를_새로_만들면_401_INVALID_TOKEN이고_공유_링크는_그대로다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc.perform(post("/api/deck/share-token"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
		// 공유 토큰은 읽기 권한이다. 공유 링크를 받은 사람이 그 링크를 끊을 수 없다.
		mockMvc.perform(post("/api/deck/share-token").header(HttpHeaders.AUTHORIZATION, "Bearer " + deck.shareToken()))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("INVALID_TOKEN"));

		mockMvc.perform(get("/api/p/" + deck.shareToken())).andExpect(status().isOk());
	}

	private String rotateShareToken(TestDeck deck) throws Exception {
		String body = mockMvc.perform(post("/api/deck/share-token").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		return JsonPath.read(body, "$.shareToken");
	}

	@Test
	void 덱을_삭제하면_슬라이드와_덱_이미지와_PDF_작업이_함께_사라지고_다른_덱이_쓰는_이미지_파일은_남는다() throws Exception {
		TestDeck deck = api.createDeck();
		TestDeck otherDeck = api.createDeck();
		long sharedFileId = api.insertImageFile(1600, 900);
		api.insertDeckImage(deck.id(), sharedFileId, "READY");
		api.insertDeckImage(otherDeck.id(), sharedFileId, "READY");
		api.insertPdfExport(deck.id(), 0);

		mockMvc
			.perform(delete("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, "\"0\""))
			.andExpect(status().isNoContent());

		assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM deck WHERE id = ?", Integer.class, deck.id()))
			.isZero();
		assertThat(api.count("slide", deck.id())).isZero();
		assertThat(api.count("deck_image", deck.id())).isZero();
		assertThat(api.count("pdf_export", deck.id())).isZero();
		// 다른 덱이 쓰는 파일과 그 덱의 이미지는 그대로다.
		assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM image_file WHERE id = ?", Integer.class,
				sharedFileId))
			.isEqualTo(1);
		assertThat(api.count("deck_image", otherDeck.id())).isEqualTo(1);
		// 지워진 덱의 토큰은 더 이상 통하지 않는다.
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void 덱_제목이_비어_있으면_400_VALIDATION_FAILED다() throws Exception {
		mockMvc
			.perform(post("/api/decks").contentType(MediaType.APPLICATION_JSON)
				.content("{\"title\": \" \", \"coverTitle\": \"3분기 성과\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
			.andExpect(jsonPath("$.violations[0].field").value("title"));
	}

	// 편집 화면이 받는 이미지 목록: 상태와, READY면 크기별 주소·가로세로·대표 색.
	@Test
	void 덱_조회는_이_덱의_이미지를_상태와_함께_돌려준다() throws Exception {
		TestDeck deck = api.createDeck();
		long readyId = api.insertReadyImage(deck.id(), 1600, 900);
		long processingId = api.insertDeckImage(deck.id(), null, "PROCESSING");

		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.images.length()").value(2))
			.andExpect(jsonPath("$.images[0].id").value(readyId))
			.andExpect(jsonPath("$.images[0].status").value("READY"))
			.andExpect(jsonPath("$.images[0].width").value(1600))
			.andExpect(jsonPath("$.images[0].height").value(900))
			.andExpect(jsonPath("$.images[0].dominantColor").value("#336699"))
			// 원본(1600)보다 큰 1920은 없다.
			.andExpect(jsonPath("$.images[0].variants.length()").value(2))
			.andExpect(jsonPath("$.images[0].variants[1].width").value(1080))
			.andExpect(jsonPath("$.images[1].id").value(processingId))
			.andExpect(jsonPath("$.images[1].status").value("PROCESSING"))
			.andExpect(jsonPath("$.images[1].variants").doesNotExist());
	}

}
