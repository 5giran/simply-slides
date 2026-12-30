package com.simplyslides.slide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.stream.IntStream;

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
 * Issue #6 완료 조건 중 【통합】: 슬라이드 생성·수정·삭제 (docs/acceptance.md 2절).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class SlideApiTests {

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
	void 레이아웃_규칙을_어기면_400과_violations가_온다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc.perform(authorized(post("/api/deck/slides"), deck).content("""
				{"layout": "PHOTO_TEXT", "content": {"text": ""}}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("LAYOUT_RULE_VIOLATION"))
			.andExpect(jsonPath("$.violations.length()").value(2))
			.andExpect(jsonPath("$.violations[0].field").value("image"))
			.andExpect(jsonPath("$.violations[0].reason").value("REQUIRED"))
			.andExpect(jsonPath("$.violations[1].field").value("text"));

		// 거부된 요청은 아무것도 바꾸지 않는다. 버전도 그대로다.
		assertThat(api.version(deck)).isZero();
		assertThat(api.positions(deck)).containsExactly(0, 1);
	}

	@Test
	void 슬라이드_내용이_다른_덱의_이미지를_가리키면_400_INVALID_IMAGE_REFERENCE다() throws Exception {
		TestDeck deck = api.createDeck();
		TestDeck otherDeck = api.createDeck();
		long othersImageId = api.insertReadyImage(otherDeck.id(), 1600, 900);
		long myImageId = api.insertReadyImage(deck.id(), 1600, 900);

		mockMvc
			.perform(authorized(post("/api/deck/slides"), deck).content("""
					{"layout": "FULL_PHOTO", "content": {"image": {"imageId": %d}}}
					""".formatted(othersImageId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("INVALID_IMAGE_REFERENCE"));

		// 이 덱의 이미지는 통과한다.
		mockMvc
			.perform(authorized(post("/api/deck/slides"), deck).content("""
					{"layout": "FULL_PHOTO", "content": {"image": {"imageId": %d}}}
					""".formatted(myImageId)))
			.andExpect(status().isCreated());
	}

	// Issue #110: 강조할 글자 범위(docs/acceptance.md 2절 "강조 고르기"). 인쇄용 조회는 PdfApiTests에 있다.
	@Test
	void 강조를_넣어_저장하면_편집_조회와_공유_조회에_같은_값이_온다() throws Exception {
		TestDeck deck = api.createDeck();
		long slideId = api.addStatement(deck, "발표까지 10분");

		mockMvc.perform(authorized(put("/api/deck/slides/" + slideId), deck).content("""
				{"layout": "STATEMENT", "content": {"text": "발표까지 10분", "emphasis": {"field": "text", "start": 0, "end": 2}}}
				"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.emphasis.end").value(2));

		for (MockHttpServletRequestBuilder read : List.of(
				get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()), get("/api/p/" + deck.shareToken()))) {
			mockMvc.perform(read)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.slides[1].content.emphasis.field").value("text"))
				.andExpect(jsonPath("$.slides[1].content.emphasis.start").value(0))
				.andExpect(jsonPath("$.slides[1].content.emphasis.end").value(2));
		}
	}

	@Test
	void 넣을_자리를_생략하면_뒷표지_바로_앞에_들어가고_뒷표지는_계속_마지막이다() throws Exception {
		TestDeck deck = api.createDeck();
		long first = api.addStatement(deck, "첫 번째");

		mockMvc.perform(authorized(post("/api/deck/slides"), deck).content("""
				{"layout": "STATEMENT", "content": {"text": "두 번째"}}
				"""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.position").value(2));

		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(jsonPath("$.slides.length()").value(4))
			.andExpect(jsonPath("$.slides[0].layout").value("FRONT_COVER"))
			.andExpect(jsonPath("$.slides[1].id").value(first))
			.andExpect(jsonPath("$.slides[2].content.text").value("두 번째"))
			.andExpect(jsonPath("$.slides[3].layout").value("BACK_COVER"))
			.andExpect(jsonPath("$.slides[3].position").value(3));
	}

	@Test
	void 넣을_자리를_주면_그_자리에_들어가고_뒤의_슬라이드가_한_칸씩_밀린다() throws Exception {
		TestDeck deck = api.createDeck();
		long a = api.addStatement(deck, "A");
		long b = api.addStatement(deck, "B");
		List<Long> covers = api.slideIdsInOrder(deck);

		String body = mockMvc.perform(authorized(post("/api/deck/slides"), deck).content("""
				{"layout": "STATEMENT", "content": {"text": "새 슬라이드"}, "position": 1}
				"""))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		long inserted = ((Number) com.jayway.jsonpath.JsonPath.read(body, "$.id")).longValue();

		assertThat(api.slideIdsInOrder(deck)).containsExactly(covers.getFirst(), inserted, a, b, covers.getLast());
		assertThat(api.positions(deck)).containsExactly(0, 1, 2, 3, 4);
	}

	@Test
	void 표지_자리에는_슬라이드를_넣을_수_없다() throws Exception {
		TestDeck deck = api.createDeck();

		// 0번은 앞표지 앞, 2번은 뒷표지(1번) 뒤다.
		for (int position : List.of(0, 2)) {
			mockMvc.perform(authorized(post("/api/deck/slides"), deck).content("""
					{"layout": "STATEMENT", "content": {"text": "문장"}, "position": %d}
					""".formatted(position)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("COVER_SLIDE_LOCKED"));
		}
		// 표지 레이아웃의 슬라이드를 새로 만들 수도 없다.
		mockMvc.perform(authorized(post("/api/deck/slides"), deck).content("""
				{"layout": "FRONT_COVER", "content": {"title": "표지 하나 더"}}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("COVER_SLIDE_LOCKED"));
	}

	@Test
	void 슬라이드가_100장인_덱에_추가하면_400_DECK_LIMIT_EXCEEDED다() throws Exception {
		TestDeck deck = api.createDeck();
		// 표지 2장 + 98장 = 100장. 준비는 행을 직접 넣는다(뒷표지를 99번으로 옮기고 1~98번을 채운다).
		jdbcTemplate.update("UPDATE slide SET position = 99 WHERE deck_id = ? AND layout = 'BACK_COVER'", deck.id());
		jdbcTemplate.batchUpdate(
				"INSERT INTO slide (deck_id, position, layout, content) VALUES (?, ?, 'STATEMENT', '{\"text\": \"문장\"}')",
				IntStream.rangeClosed(1, 98).mapToObj(position -> new Object[] { deck.id(), position }).toList());
		assertThat(api.count("slide", deck.id())).isEqualTo(100);

		mockMvc.perform(authorized(post("/api/deck/slides"), deck).content("""
				{"layout": "STATEMENT", "content": {"text": "101번째"}}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("DECK_LIMIT_EXCEEDED"));

		assertThat(api.count("slide", deck.id())).isEqualTo(100);
	}

	@Test
	void 사진_꽉_슬라이드를_PUT으로_한_문장_레이아웃으로_바꾸면_200이고_조회하면_바뀌어_있다() throws Exception {
		TestDeck deck = api.createDeck();
		long imageId = api.insertReadyImage(deck.id(), 1600, 900);
		long slideId = api.addSlide(deck, "FULL_PHOTO",
				"{\"image\": {\"imageId\": %d}, \"caption\": \"캡션\"}".formatted(imageId));

		mockMvc.perform(authorized(put("/api/deck/slides/" + slideId), deck).content("""
				{"layout": "STATEMENT", "content": {"text": "사진 대신 한 문장"}}
				"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.layout").value("STATEMENT"));

		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(jsonPath("$.slides[1].id").value(slideId))
			.andExpect(jsonPath("$.slides[1].position").value(1))
			.andExpect(jsonPath("$.slides[1].layout").value("STATEMENT"))
			.andExpect(jsonPath("$.slides[1].content.text").value("사진 대신 한 문장"))
			// 예전 레이아웃의 칸은 남지 않는다.
			.andExpect(jsonPath("$.slides[1].content.image").doesNotExist())
			.andExpect(jsonPath("$.slides[1].content.caption").doesNotExist());
	}

	@Test
	void 표지는_내용만_고칠_수_있고_레이아웃은_바꿀_수_없다() throws Exception {
		TestDeck deck = api.createDeck();
		long frontCover = api.slideIdsInOrder(deck).getFirst();

		mockMvc.perform(authorized(put("/api/deck/slides/" + frontCover), deck).content("""
				{"layout": "FRONT_COVER", "content": {"title": "고친 제목", "subtitle": "홍길동"}}
				"""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.title").value("고친 제목"));

		mockMvc.perform(authorized(put("/api/deck/slides/" + frontCover), deck).content("""
				{"layout": "STATEMENT", "content": {"text": "표지를 문장으로"}}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("COVER_SLIDE_LOCKED"));
	}

	@Test
	void 앞표지나_뒷표지를_삭제하면_400_COVER_SLIDE_LOCKED다() throws Exception {
		TestDeck deck = api.createDeck();
		List<Long> covers = api.slideIdsInOrder(deck);

		for (long cover : covers) {
			mockMvc.perform(authorized(delete("/api/deck/slides/" + cover), deck))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("COVER_SLIDE_LOCKED"));
		}

		assertThat(api.slideIdsInOrder(deck)).isEqualTo(covers);
	}

	@Test
	void 가운데_슬라이드를_삭제하면_나머지의_순서가_0부터_빈틈없이_다시_이어진다() throws Exception {
		TestDeck deck = api.createDeck();
		long a = api.addStatement(deck, "A");
		long b = api.addStatement(deck, "B");
		long c = api.addStatement(deck, "C");
		List<Long> before = api.slideIdsInOrder(deck);

		mockMvc.perform(authorized(delete("/api/deck/slides/" + b), deck)).andExpect(status().isNoContent());

		assertThat(api.slideIdsInOrder(deck)).containsExactly(before.getFirst(), a, c, before.getLast());
		assertThat(api.positions(deck)).containsExactly(0, 1, 2, 3);
	}

	@Test
	void 다른_덱의_슬라이드는_찾을_수_없다() throws Exception {
		TestDeck deck = api.createDeck();
		TestDeck otherDeck = api.createDeck();
		long othersSlide = api.addStatement(otherDeck, "남의 슬라이드");

		mockMvc.perform(authorized(delete("/api/deck/slides/" + othersSlide), deck))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));

		assertThat(api.count("slide", otherDeck.id())).isEqualTo(3);
	}

	// 글자는 항상 텍스트다. 서버는 HTML로 해석하거나 바꾸지 않고 받은 그대로 저장하고 돌려준다.
	@Test
	void 문장에_script_태그를_저장하면_그대로_저장되고_그대로_내려간다() throws Exception {
		TestDeck deck = api.createDeck();
		String script = "<script>alert(1)</script>";

		long slideId = api.addStatement(deck, script);

		assertThat(jdbcTemplate.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(content, '$.text')) FROM slide WHERE id = ?",
				String.class, slideId))
			.isEqualTo(script);
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(jsonPath("$.slides[1].content.text").value(script));
	}

	// 편집 토큰, 지금 덱 버전(If-Match), JSON 본문 형식을 붙인다.
	private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request, TestDeck deck) {
		return request.header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.header(HttpHeaders.IF_MATCH, api.ifMatch(deck))
			.contentType(MediaType.APPLICATION_JSON);
	}

}
