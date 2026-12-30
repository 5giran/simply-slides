package com.simplyslides.common.error;

import java.time.Duration;
import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * 서비스 규칙을 어겼을 때 던지는 예외. 어떤 에러인지는 ErrorCode가 정하고,
 * message는 응답의 detail로 그대로 나가므로 사용자에게 보여도 되는 문장만 넣는다.
 * violations는 칸별 이유가 있을 때만 채운다(레이아웃 규칙 위반).
 * retryAfter는 "잠시 뒤 다시 시도하면 되는" 에러(대기열 가득 참, 요청 횟수 초과, 소재 제공자·LLM·DB 장애)에만 넣는다. 응답의 Retry-After 헤더가 된다.
 */
public class ApiException extends RuntimeException {

	private final ErrorCode errorCode;

	private final List<Violation> violations;

	private final @Nullable Duration retryAfter;

	public ApiException(ErrorCode errorCode, String message) {
		this(errorCode, message, List.of(), null);
	}

	public ApiException(ErrorCode errorCode, String message, List<Violation> violations) {
		this(errorCode, message, violations, null);
	}

	public ApiException(ErrorCode errorCode, String message, Duration retryAfter) {
		this(errorCode, message, List.of(), retryAfter);
	}

	private ApiException(ErrorCode errorCode, String message, List<Violation> violations,
			@Nullable Duration retryAfter) {
		super(message);
		this.errorCode = errorCode;
		this.violations = List.copyOf(violations);
		this.retryAfter = retryAfter;
	}

	public ErrorCode getErrorCode() {
		return errorCode;
	}

	public List<Violation> getViolations() {
		return violations;
	}

	public @Nullable Duration getRetryAfter() {
		return retryAfter;
	}

}
