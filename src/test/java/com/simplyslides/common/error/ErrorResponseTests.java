package com.simplyslides.common.error;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.simplyslides.TestcontainersConfiguration;

/**
 * Issue #3 완료 조건: 에러 응답이 RFC 9457 Problem Details 형식이고 code 필드가 있다.
 * 아직 기능 엔드포인트가 없어서 ErrorTestController(테스트 전용)로 에러를 낸다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ErrorResponseTests {

	@Autowired
	MockMvc mockMvc;

	@Test
	void 검증_실패는_Problem_Details_형식이고_code가_VALIDATION_FAILED다() throws Exception {
		mockMvc.perform(post("/test/errors/validation").contentType(MediaType.APPLICATION_JSON).content("""
				{"title": ""}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.title").value("Bad Request"))
			.andExpect(jsonPath("$.status").value(400))
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	@Test
	void 검증_실패는_violations에_필드별_이유를_담는다() throws Exception {
		mockMvc.perform(post("/test/errors/validation").contentType(MediaType.APPLICATION_JSON).content("""
				{"title": ""}
				"""))
			.andExpect(jsonPath("$.violations.length()").value(1))
			.andExpect(jsonPath("$.violations[0].field").value("title"))
			.andExpect(jsonPath("$.violations[0].reason").value("REQUIRED"));
	}

	@Test
	void 잘못된_JSON은_400_VALIDATION_FAILED다() throws Exception {
		mockMvc.perform(post("/test/errors/validation").contentType(MediaType.APPLICATION_JSON).content("{잘못된 JSON"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	@Test
	void 타입이_틀린_값은_400_VALIDATION_FAILED다() throws Exception {
		mockMvc.perform(post("/test/errors/validation").contentType(MediaType.APPLICATION_JSON).content("""
				{"title": "제목", "count": "숫자가 아님"}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
	}

	@Test
	void 없는_경로는_404_NOT_FOUND다() throws Exception {
		mockMvc.perform(get("/api/no-such-path"))
			.andExpect(status().isNotFound())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.code").value("NOT_FOUND"));
	}

	@Test
	void 도메인_예외는_ErrorCode의_상태와_code로_응답한다() throws Exception {
		mockMvc.perform(get("/test/errors/domain"))
			.andExpect(status().isPreconditionFailed())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.status").value(412))
			.andExpect(jsonPath("$.code").value("VERSION_CONFLICT"))
			.andExpect(jsonPath("$.detail").value("덱이 다른 곳에서 수정되었습니다. 다시 불러온 뒤 시도하세요."));
	}

	@Test
	void 예상_못_한_예외는_500_INTERNAL_ERROR이고_예외_메시지가_응답에_없다() throws Exception {
		mockMvc.perform(get("/test/errors/unexpected"))
			.andExpect(status().isInternalServerError())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
			.andExpect(content().string(not(containsString(ErrorTestController.SECRET_MESSAGE))))
			.andExpect(content().string(not(containsString("IllegalStateException"))));
	}

	// api.md 에러 코드 표에 없는 상태(405 등)는 code 없이 표준 형식만 내려간다.
	@Test
	void 지원하지_않는_메서드는_405_Problem_Details이고_code가_없다() throws Exception {
		mockMvc.perform(delete("/test/errors/validation"))
			.andExpect(status().isMethodNotAllowed())
			.andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.code").doesNotExist());
	}

}
