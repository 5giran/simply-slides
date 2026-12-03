package com.simplyslides.slide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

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
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * Issue #7 완료 조건 중 순서 변경 (docs/acceptance.md 2절 "순서 변경").
 * 모든 테스트가 [앞표지, A, B, C, 뒷표지] 덱에서 시작한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class SlideMoveTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	DeckApi api;

	TestDeck deck;

	long front, a, b, c, back;

	@BeforeEach
	void setUp() throws Exception {
		api = new DeckApi(mockMvc, jdbcTemplate);
		deck = api.createDeck();
		a = api.addStatement(deck, "A");
		b = api.addStatement(deck, "B");
		c = api.addStatement(deck, "C");
		List<Long> ids = api.slideIdsInOrder(deck);
		front = ids.getFirst();
		back = ids.getLast();
	}

	@Test
	void C를_1번_자리로_옮기면_앞표지_C_A_B_뒷표지가_된다() throws Exception {
		move(c, 1).andExpect(status().isOk())
			// 응답은 덱 전체의 새 순서다.
			.andExpect(jsonPath("$.length()").value(5))
			.andExpect(jsonPath("$[1].id").value(c))
			.andExpect(jsonPath("$[1].position").value(1))
			.andExpect(jsonPath("$[2].id").value(a));

		assertThat(api.slideIdsInOrder(deck)).containsExactly(front, c, a, b, back);
	}

	@Test
	void A를_3번_자리로_옮기면_앞표지_B_C_A_뒷표지가_된다() throws Exception {
		move(a, 3).andExpect(status().isOk());

		assertThat(api.slideIdsInOrder(deck)).containsExactly(front, b, c, a, back);
	}

	@Test
	void A를_앞표지_자리나_뒷표지_자리로_옮기면_400_COVER_SLIDE_LOCKED다() throws Exception {
		for (int coverPosition : List.of(0, 4)) {
			move(a, coverPosition).andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("COVER_SLIDE_LOCKED"));
		}

		assertThat(api.slideIdsInOrder(deck)).containsExactly(front, a, b, c, back);
	}

	@Test
	void 앞표지나_뒷표지를_옮기려_하면_400_COVER_SLIDE_LOCKED다() throws Exception {
		move(front, 2).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COVER_SLIDE_LOCKED"));
		move(back, 2).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COVER_SLIDE_LOCKED"));

		assertThat(api.slideIdsInOrder(deck)).containsExactly(front, a, b, c, back);
	}

	@Test
	void 순서를_여러_번_바꿔도_순서_값은_0부터_빈틈없이_이어지고_중복이_없다() throws Exception {
		move(c, 1).andExpect(status().isOk());
		assertThat(api.positions(deck)).containsExactly(0, 1, 2, 3, 4);
		move(c, 3).andExpect(status().isOk());
		assertThat(api.positions(deck)).containsExactly(0, 1, 2, 3, 4);
		move(b, 2).andExpect(status().isOk());
		assertThat(api.positions(deck)).containsExactly(0, 1, 2, 3, 4);
		// 제자리로 옮겨도 깨지지 않는다.
		move(b, 2).andExpect(status().isOk());
		assertThat(api.positions(deck)).containsExactly(0, 1, 2, 3, 4);

		assertThat(api.slideIdsInOrder(deck)).containsExactly(front, a, b, c, back);
	}

	private ResultActions move(long slideId, int position) throws Exception {
		return mockMvc.perform(put("/api/deck/slides/" + slideId + "/position")
			.header(HttpHeaders.AUTHORIZATION, deck.bearer())
			.header(HttpHeaders.IF_MATCH, api.ifMatch(deck))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"position\": " + position + "}"));
	}

}
