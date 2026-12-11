package com.simplyslides.stock;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;
import com.simplyslides.support.DeckApi;
import com.simplyslides.support.DeckApi.TestDeck;

/**
 * Pixabay API 키가 없을 때 (docs/acceptance.md 4절). 다른 테스트들과 같은 설정이다: 키도 가짜 서버도 없다.
 * 이 설정으로 앱이 뜬다는 것 자체가 "키가 없어도 앱은 뜬다"의 확인이다.
 * Pixabay 주소는 기본값(진짜 주소)이지만 키가 없으면 부르지 않으므로 테스트가 바깥으로 나가지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class StockWithoutKeyTests {

	@Autowired
	MockMvc mockMvc;

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void API_키가_없으면_검색은_빈_목록과_available_false다() throws Exception {
		TestDeck deck = new DeckApi(mockMvc, jdbcTemplate).createDeck();

		mockMvc.perform(get("/api/stock-photos").param("query", "cat").header(HttpHeaders.AUTHORIZATION, deck.bearer()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.available").value(false))
			.andExpect(jsonPath("$.photos").isEmpty());
	}

}
