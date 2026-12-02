package com.simplyslides.common.error;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

/**
 * 에러 응답 형식을 확인하려고 일부러 에러를 내는 컨트롤러.
 * src/test에만 있어서 운영 jar에는 들어가지 않는다.
 * 테스트를 돌릴 때는 src/test 클래스도 com.simplyslides 아래에 있어 컴포넌트 스캔으로 함께 등록된다.
 */
@RestController
@RequestMapping("/test/errors")
class ErrorTestController {

	static final String SECRET_MESSAGE = "jdbc:mysql://internal-db:3306 연결 실패";

	record TitleRequest(@NotBlank(message = "REQUIRED") String title, Integer count) {
	}

	@PostMapping("/validation")
	TitleRequest validation(@Valid @RequestBody TitleRequest request) {
		return request;
	}

	@GetMapping("/domain")
	void domain() {
		throw new ApiException(ErrorCode.VERSION_CONFLICT, "덱이 다른 곳에서 수정되었습니다. 다시 불러온 뒤 시도하세요.");
	}

	@GetMapping("/unexpected")
	void unexpected() {
		throw new IllegalStateException(SECRET_MESSAGE);
	}

}
