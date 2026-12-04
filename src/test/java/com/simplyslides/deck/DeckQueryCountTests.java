package com.simplyslides.deck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;
import com.simplyslides.support.QueryCounter;

import jakarta.persistence.EntityManagerFactory;

/**
 * 덱 조회는 슬라이드 수와 무관하게 쿼리 수가 일정해야 한다(N+1 금지). docs/perf-plan.md 4·5번.
 * 덱은 측정 계획의 구성 그대로다: 구성원 페이지(6명, 사진 포함) 1장, 나머지 절반은 사진이 있는 슬라이드.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class DeckQueryCountTests {

	// 1) 토큰 해시로 덱 2) 덱의 슬라이드 전부 3) 덱의 이미지 전부 + 파일
	static final int FIXED_QUERIES = 3;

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
	void 슬라이드가_10장인_덱과_100장인_덱의_공유_조회_쿼리_수가_같고_3개_이하다() throws Exception {
		Map<Integer, Long> queriesBySlideCount = new LinkedHashMap<>();
		for (int slideCount : new int[] { 10, 50, 100 }) {
			TestDeck deck = api.createDeckWithImages(slideCount);

			queries.reset();
			mockMvc.perform(get("/api/p/" + deck.shareToken()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.slides.length()").value(slideCount))
				.andExpect(jsonPath("$.images.length()").value(imageCount(slideCount)));
			queriesBySlideCount.put(slideCount, queries.statements());
		}

		System.out.println("공유 조회 쿼리 수(슬라이드 수=쿼리 수): " + queriesBySlideCount);
		assertThat(queriesBySlideCount.values()).containsOnly((long) FIXED_QUERIES);
	}

	@Test
	void 슬라이드가_10장인_덱과_100장인_덱의_편집_조회_쿼리_수가_같고_3개_이하다() throws Exception {
		Map<Integer, Long> queriesBySlideCount = new LinkedHashMap<>();
		for (int slideCount : new int[] { 10, 50, 100 }) {
			TestDeck deck = api.createDeckWithImages(slideCount);

			queries.reset();
			mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.slides.length()").value(slideCount))
				.andExpect(jsonPath("$.images.length()").value(imageCount(slideCount)));
			queriesBySlideCount.put(slideCount, queries.statements());
		}

		System.out.println("편집 조회 쿼리 수(슬라이드 수=쿼리 수): " + queriesBySlideCount);
		assertThat(queriesBySlideCount.values()).containsOnly((long) FIXED_QUERIES);
	}

	// 측정 계획 5번: 바뀌지 않은 덱을 다시 볼 때 아끼는 것. 슬라이드 50장 덱.
	@Test
	void 응답_304는_쿼리_1개이고_본문이_없다() throws Exception {
		TestDeck deck = api.createDeckWithImages(50);

		queries.reset();
		MockHttpServletResponse ok = mockMvc.perform(get("/api/p/" + deck.shareToken()))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse();
		long okQueries = queries.statements();

		queries.reset();
		MockHttpServletResponse notModified = mockMvc
			.perform(get("/api/p/" + deck.shareToken()).header(HttpHeaders.IF_NONE_MATCH,
					ok.getHeader(HttpHeaders.ETAG)))
			.andExpect(status().isNotModified())
			.andReturn()
			.getResponse();
		long notModifiedQueries = queries.statements();

		System.out.println("공유 조회 50장: 200은 쿼리 %d개, 본문 %,d바이트 / 304는 쿼리 %d개, 본문 %,d바이트".formatted(okQueries,
				ok.getContentAsByteArray().length, notModifiedQueries, notModified.getContentAsByteArray().length));
		assertThat(okQueries).isEqualTo(FIXED_QUERIES);
		assertThat(notModifiedQueries).isEqualTo(1);
		assertThat(notModified.getContentAsByteArray()).isEmpty();
	}

	// 구성원 6명의 사진 + 나머지 슬라이드(표지 2장과 구성원 페이지 제외)의 절반(올림)에 사진 한 장씩.
	private static int imageCount(int slideCount) {
		return 6 + (slideCount - 3 + 1) / 2;
	}

}
