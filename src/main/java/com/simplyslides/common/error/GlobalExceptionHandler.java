package com.simplyslides.common.error;

import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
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

	// DB가 돌아온 직후에 재시도가 바로 겹치지 않게 한다.
	private static final Duration DATABASE_RETRY_AFTER = Duration.ofSeconds(5);

	// SQLSTATE의 앞 두 글자 08은 "연결 문제"다(SQL 표준). 연결 거부, 끊김, 답을 기다리다 시간 초과가 여기 든다.
	private static final String CONNECTION_FAILURE_CLASS = "08";

	// 끊긴 커넥션을 HikariCP가 버린 뒤에 그 커넥션을 또 쓰면 나는 예외의 메시지. SQLSTATE도 전용 예외 종류도 없어서 메시지로 고른다.
	// 첫 오류(08)는 Spring의 읽기 전용 설정이나 롤백이 가려서, 이 예외만 남는 경우가 있다.
	private static final String CLOSED_BY_POOL = "Connection is closed";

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
	// DB에 닿지 못한 것은 여기서 골라 503으로 답한다. 같은 원인이 어디서 났는지(트랜잭션 시작, 쿼리, 커밋)에 따라
	// 다른 Spring 예외로 싸여 오므로, 예외 종류가 아니라 안에 든 SQLException을 본다.
	@ExceptionHandler(Exception.class)
	ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
		SQLException connectionFailure = findConnectionFailure(ex);
		if (connectionFailure != null) {
			// DB가 멈춘 동안 모든 요청이 여기로 온다. 스택은 남기지 않는다.
			log.warn("DB에 닿지 못함: {}", connectionFailure.getMessage());
			return handleApiException(new ApiException(ErrorCode.SERVICE_UNAVAILABLE,
					"지금은 요청을 처리할 수 없습니다. 잠시 뒤에 다시 시도하세요.", DATABASE_RETRY_AFTER));
		}
		log.error("처리하지 못한 예외", ex);
		return ResponseEntity.internalServerError().body(problemDetail(ErrorCode.INTERNAL_ERROR));
	}

	private static @Nullable SQLException findConnectionFailure(Throwable ex) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
			if (cause instanceof SQLException sql && isConnectionFailure(sql)) {
				return sql;
			}
		}
		return null;
	}

	private static boolean isConnectionFailure(SQLException ex) {
		// HikariCP가 커넥션을 내주지 못했다. SQLSTATE는 없을 수 있다.
		if (ex instanceof SQLTransientConnectionException) {
			return true;
		}
		if (ex.getSQLState() == null) {
			return CLOSED_BY_POOL.equals(ex.getMessage());
		}
		return ex.getSQLState().startsWith(CONNECTION_FAILURE_CLASS);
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
