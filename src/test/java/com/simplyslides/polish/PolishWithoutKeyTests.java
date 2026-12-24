package com.simplyslides.polish;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * LLM의 API 키가 없을 때 (docs/acceptance.md 11절). 다른 테스트들과 같은 설정이다: 키도 가짜 LLM도 없다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class PolishWithoutKeyTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void API_키가_없으면_글_다듬기만_503_POLISH_UNAVAILABLE이고_장을_고치는_기능은_그대로_동작한다() throws Exception {
		DeckApi deckApi = new DeckApi(mockMvc, jdbcTemplate);
		TestDeck deck = deckApi.createDeck();
		long slideId = deckApi.addStatement(deck, "3분기 매출은 작년 같은 분기보다 42% 늘었고 해지율은 절반으로 줄었습니다");
		long shortSlideId = deckApi.addStatement(deck, "짧은 글");

		mockMvc.perform(post("/api/deck/slides/{slideId}/polish", slideId).header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("POLISH_UNAVAILABLE"))
			.andExpect(header().exists(HttpHeaders.RETRY_AFTER));

		// 다듬을 수 없는 장은 키가 없어도 400이다(무엇이 틀렸는지 먼저 알려 준다).
		mockMvc
			.perform(post("/api/deck/slides/{slideId}/polish", shortSlideId).header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isBadRequest());

		mockMvc
			.perform(put("/api/deck/slides/{slideId}", slideId).header(HttpHeaders.AUTHORIZATION, deck.bearer())
				.header(HttpHeaders.IF_MATCH, deckApi.ifMatch(deck))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"layout\": \"STATEMENT\", \"content\": {\"text\": \"직접 고친 글\"}}"))
			.andExpect(status().isOk());
	}

}
