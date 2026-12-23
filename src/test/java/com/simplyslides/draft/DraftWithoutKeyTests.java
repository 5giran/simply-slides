package com.simplyslides.draft;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
 * LLM의 API 키가 없을 때 (docs/acceptance.md 10절). 다른 테스트들과 같은 설정이다: 키도 가짜 LLM도 없다.
 * 이 설정으로 앱이 뜬다는 것 자체가 "키가 없어도 앱은 뜬다"의 확인이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class DraftWithoutKeyTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void API_키가_없으면_메모_초안만_503_DRAFT_UNAVAILABLE이고_빈_덱_만들기와_조회는_그대로_동작한다() throws Exception {
		mockMvc.perform(post("/api/decks/draft").contentType(MediaType.APPLICATION_JSON).content("{\"memo\": \"메모\"}"))
			.andExpect(status().isServiceUnavailable())
			.andExpect(jsonPath("$.code").value("DRAFT_UNAVAILABLE"))
			.andExpect(header().exists(HttpHeaders.RETRY_AFTER));

		// 메모의 모양이 틀린 요청은 키가 없어도 400이다(무엇이 틀렸는지 먼저 알려 준다).
		mockMvc.perform(post("/api/decks/draft").contentType(MediaType.APPLICATION_JSON).content("{\"memo\": \"\"}"))
			.andExpect(status().isBadRequest());

		TestDeck deck = new DeckApi(mockMvc, jdbcTemplate).createDeck();
		mockMvc.perform(get("/api/deck").header(HttpHeaders.AUTHORIZATION, deck.bearer())).andExpect(status().isOk());
	}

}
