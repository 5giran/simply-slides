package com.simplyslides.deck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.auth.Tokens;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.QueryCounter;

import jakarta.persistence.EntityManagerFactory;

/**
 * Issue #11 완료 조건: 공유 조회와 ETag (docs/acceptance.md 6절).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ShareApiTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Autowired
	EntityManagerFactory entityManagerFactory;

	DeckApi api;

	QueryCounter queries;

	@BeforeEach
	void setUp() {
		api = new DeckApi(mockMvc, jdbcTemplate);
		queries = new QueryCounter(entityManagerFactory);
	}

	@Test
	void 공유_조회는_덱과_순서대로_정렬된_슬라이드_전부와_이미지_정보를_한_번에_반환한다() throws Exception {
		TestDeck deck = api.createDeck("분기 보고", "3분기 성과");
		long imageId = api.insertReadyImage(deck.id(), 4000, 3000);
		jdbcTemplate.update("""
				UPDATE deck_image SET source = 'PIXABAY', author_name = '홍길동',
					author_url = 'https://pixabay.com/users/hong-1/', source_url = 'https://pixabay.com/photos/cat-1/'
				WHERE id = ?
				""", imageId);
		String contentHash = jdbcTemplate.queryForObject("""
				SELECT f.content_hash FROM image_file f JOIN deck_image i ON i.image_file_id = f.id WHERE i.id = ?
				""", String.class, imageId);
		api.addStatement(deck, "첫 문장");
		long photoSlide = api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(imageId));

		mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(jsonPath("$.title").value("분기 보고"))
			// 슬라이드 전부, 순서대로
			.andExpect(jsonPath("$.slides.length()").value(4))
			.andExpect(jsonPath("$.slides[0].layout").value("FRONT_COVER"))
			.andExpect(jsonPath("$.slides[0].content.title").value("3분기 성과"))
			.andExpect(jsonPath("$.slides[1].content.text").value("첫 문장"))
			.andExpect(jsonPath("$.slides[2].id").value(photoSlide))
			.andExpect(jsonPath("$.slides[2].content.image.imageId").value(imageId))
			.andExpect(jsonPath("$.slides[3].layout").value("BACK_COVER"))
			.andExpect(jsonPath("$.slides[*].position").value(org.hamcrest.Matchers.contains(0, 1, 2, 3)))
			// 이미지: 크기별 주소, 가로세로, 대표 색, 출처
			.andExpect(jsonPath("$.images.length()").value(1))
			.andExpect(jsonPath("$.images[0].id").value(imageId))
			.andExpect(jsonPath("$.images[0].status").value("READY"))
			.andExpect(jsonPath("$.images[0].width").value(4000))
			.andExpect(jsonPath("$.images[0].height").value(3000))
			.andExpect(jsonPath("$.images[0].dominantColor").value("#336699"))
			.andExpect(jsonPath("$.images[0].variants.length()").value(3))
			.andExpect(jsonPath("$.images[0].variants[0].width").value(480))
			.andExpect(jsonPath("$.images[0].variants[0].url").value(endsWith("/" + contentHash + "/480.webp")))
			.andExpect(jsonPath("$.images[0].variants[2].url").value(endsWith("/" + contentHash + "/1920.webp")))
			.andExpect(jsonPath("$.images[0].source").value("PIXABAY"))
			.andExpect(jsonPath("$.images[0].authorName").value("홍길동"))
			.andExpect(jsonPath("$.images[0].authorUrl").value("https://pixabay.com/users/hong-1/"))
			.andExpect(jsonPath("$.images[0].sourceUrl").value("https://pixabay.com/photos/cat-1/"));
	}

	@Test
	void 공유_조회_응답에_편집_토큰이나_그_해시가_없다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andExpect(content().string(not(containsString(deck.editToken()))))
			.andExpect(content().string(not(containsString(Tokens.sha256Hex(deck.editToken())))))
			.andExpect(content().string(not(containsString("oken"))));
	}

	// 슬라이드가 쓰지 않는 이미지(올리기만 한 사진)는 공유 화면에 나가지 않는다.
	@Test
	void 공유_조회에는_슬라이드가_쓰는_이미지만_들어_있다() throws Exception {
		TestDeck deck = api.createDeck();
		long used = api.insertReadyImage(deck.id(), 1600, 900);
		api.insertReadyImage(deck.id(), 1600, 900);
		api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(used));

		mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(jsonPath("$.images.length()").value(1))
			.andExpect(jsonPath("$.images[0].id").value(used));
	}

	@Test
	void 공유_조회_응답의_ETag를_If_None_Match로_보내면_304이고_본문이_없다() throws Exception {
		TestDeck deck = api.createDeck();
		String etag = shareEtag(deck);

		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, etag))
			.andExpect(status().isNotModified())
			.andExpect(header().string(HttpHeaders.ETAG, etag))
			.andExpect(content().string(""));
	}

	// 브라우저가 응답을 저장해 두고 매번 If-None-Match로 물어보게 한다(no-store면 ETag가 쓰이지 않는다).
	@Test
	void 공유_조회_응답은_Cache_Control이_no_cache다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"));
		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, shareEtag(deck)))
			.andExpect(status().isNotModified())
			.andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"));
	}

	@Test
	void 슬라이드를_수정한_뒤_예전_ETag로_조회하면_200과_새_ETag가_온다() throws Exception {
		TestDeck deck = api.createDeck();
		long slideId = api.addStatement(deck, "처음 문장");
		String oldEtag = shareEtag(deck);

		mockMvc
			.perform(put("/api/deck/slides/" + slideId).header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, api.ifMatch(deck))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"layout\": \"STATEMENT\", \"content\": {\"text\": \"고친 문장\"}}"))
			.andExpect(status().isOk());

		String newEtag = mockMvc
			.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, oldEtag))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.slides[1].content.text").value("고친 문장"))
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
		assertThat(newEtag).isNotNull().isNotEqualTo(oldEtag);
	}

	// 이미지 처리가 끝나도 덱 버전은 그대로다. 그래도 공유 화면의 내용은 달라졌으므로 ETag는 바뀌어야 한다.
	@Test
	void 덱_이미지_하나가_READY가_된_뒤_예전_ETag로_조회하면_200이다() throws Exception {
		TestDeck deck = api.createDeck();
		long imageId = api.insertDeckImage(deck.id(), null, "PROCESSING");
		api.addSlide(deck, "FULL_PHOTO", "{\"image\": {\"imageId\": %d}}".formatted(imageId));
		String oldEtag = shareEtag(deck);
		long versionBefore = api.version(deck);

		// 처리 완료(이미지 기능이 할 일을 행으로 직접 흉내 낸다).
		jdbcTemplate.update("""
				UPDATE deck_image SET image_file_id = ?, status = 'READY',
					status_changed_at = UTC_TIMESTAMP(6) + INTERVAL 1 SECOND
				WHERE id = ?
				""", api.insertImageFile(1600, 900), imageId);

		assertThat(api.version(deck)).isEqualTo(versionBefore);
		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, oldEtag))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.images[0].status").value("READY"))
			.andExpect(jsonPath("$.images[0].variants.length()").value(2));
	}

	@Test
	void 응답_304를_판단할_때는_슬라이드를_읽는_쿼리가_실행되지_않는다() throws Exception {
		TestDeck deck = api.createDeckWithImages(10);
		String etag = shareEtag(deck);

		queries.reset();
		mockMvc.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH, etag))
			.andExpect(status().isNotModified());

		// 덱 한 건 + 이미지 집계를 읽는 쿼리 하나뿐이다.
		assertThat(queries.statements()).isEqualTo(1);
		assertThat(queries.slidesLoaded()).isZero();
	}

	@Test
	void 틀린_공유_토큰으로_조회하면_404다() throws Exception {
		TestDeck deck = api.createDeck();

		mockMvc.perform(get("/api/p/no-such-token"))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
		// 편집 토큰은 공유 토큰 자리에서 통하지 않는다.
		mockMvc.perform(get("/api/p/" + deck.editToken())).andExpect(status().isNotFound());
	}

	private String shareEtag(TestDeck deck) throws Exception {
		return mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getHeader(HttpHeaders.ETAG);
	}

}
