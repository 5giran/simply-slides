package com.simplyslides.common.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;

/**
 * Spring Security는 설정이 없으면 모든 요청을 401로 막는다.
 * 편집 API(/api/deck 아래)가 아닌 경로는 허용이므로, 요청이 Security에서 막히지 않고 뒤(DispatcherServlet)까지 닿는지 확인한다.
 * 없는 경로를 부르므로 닿았다면 404다. 편집 API의 401은 DeckApiTests가 확인한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class SecurityConfigTests {

	@Autowired
	MockMvc mockMvc;

	@Test
	void 인증_없는_요청이_401로_막히지_않는다() throws Exception {
		mockMvc.perform(get("/api/no-such-path")).andExpect(status().isNotFound());
	}

	@Test
	void CSRF_토큰_없는_POST가_403으로_막히지_않는다() throws Exception {
		mockMvc.perform(post("/api/no-such-path")).andExpect(status().isNotFound());
	}

}
