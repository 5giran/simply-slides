package com.simplyslides.common.error;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * 모든 컨트롤러의 예외를 한 곳에서 RFC 9457 Problem Details 응답으로 바꾼다.
 * 부모 클래스(ResponseEntityExceptionHandler)가 Spring MVC 표준 예외(검증 실패, JSON 파싱 실패, 없는 경로 등)를
 * 이미 Problem Details로 만들어 주므로, 여기서는 code와 violations를 더하고 나머지 예외를 처리한다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	private static final String CODE = "code";

	private static final String VIOLATIONS = "violations";

	// 서비스 규칙 위반. 상태와 code는 ErrorCode가, detail은 예외 메시지가 정한다.
	@ExceptionHandler(ApiException.class)
	ResponseEntity<ProblemDetail> handleApiException(ApiException ex) {
		ProblemDetail problem = problemDetail(ex.getErrorCode());
		problem.setDetail(ex.getMessage());
		if (!ex.getViolations().isEmpty()) {
			problem.setProperty(VIOLATIONS, ex.getViolations());
		}
		ResponseEntity.BodyBuilder response = ResponseEntity.status(ex.getErrorCode().status());
		if (ex.getRetryAfter() != null) {
			// 몇 초 뒤에 다시 시도하면 되는지 알려 준다(503 QUEUE_FULL, 429 RATE_LIMITED).
			response.header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfter().toSeconds()));
		}
		return response.body(problem);
	}

	// 예상하지 못한 예외. 메시지와 스택은 로그에만 남기고 응답에는 넣지 않는다(내부 구조 노출 방지).
	@ExceptionHandler(Exception.class)
	ProblemDetail handleUnexpected(Exception ex) {
		log.error("처리하지 못한 예외", ex);
		return problemDetail(ErrorCode.INTERNAL_ERROR);
	}

	// @Valid 검증 실패. reason은 DTO의 제약 애너테이션 message에 적은 값이다(예: @NotBlank(message = "REQUIRED")).
	@Override
	protected @Nullable ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		List<Violation> violations = ex.getBindingResult()
			.getFieldErrors()
			.stream()
			.map(error -> new Violation(error.getField(), error.getDefaultMessage()))
			.toList();
		ex.getBody().setProperty(VIOLATIONS, violations);
		return super.handleMethodArgumentNotValid(ex, headers, status, request);
	}

	// 부모 클래스가 처리하는 모든 표준 예외가 마지막에 지나가는 곳. 여기서 code를 더한다.
	@Override
	protected @Nullable ResponseEntity<Object> handleExceptionInternal(Exception ex, @Nullable Object body,
			HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
		if (statusCode.is5xxServerError()) {
			log.error("요청 처리 실패", ex);
		}
		ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
		if (response != null && response.getBody() instanceof ProblemDetail problem) {
			ErrorCode code = codeForStandardException(statusCode);
			if (code != null) {
				problem.setProperty(CODE, code.name());
			}
		}
		return response;
	}

	// Spring MVC 표준 예외의 HTTP 상태 → code. api.md 에러 코드 표에 뜻이 맞는 code가 있는 상태만 옮긴다.
	// 그 밖의 상태(405, 406 등)는 code 없이 표준 Problem Details만 내려간다.
	private static @Nullable ErrorCode codeForStandardException(HttpStatusCode status) {
		return switch (status.value()) {
			case 400 -> ErrorCode.VALIDATION_FAILED;
			case 404 -> ErrorCode.NOT_FOUND;
			case 500 -> ErrorCode.INTERNAL_ERROR;
			default -> null;
		};
	}

	private static ProblemDetail problemDetail(ErrorCode code) {
		ProblemDetail problem = ProblemDetail.forStatus(code.status());
		problem.setProperty(CODE, code.name());
		return problem;
	}

}
