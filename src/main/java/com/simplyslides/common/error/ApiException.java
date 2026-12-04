package com.simplyslides.common.error;

import java.util.List;

/**
 * 서비스 규칙을 어겼을 때 던지는 예외. 어떤 에러인지는 ErrorCode가 정하고,
 * message는 응답의 detail로 그대로 나가므로 사용자에게 보여도 되는 문장만 넣는다.
 * violations는 칸별 이유가 있을 때만 채운다(레이아웃 규칙 위반).
 */
public class ApiException extends RuntimeException {

	private final ErrorCode errorCode;

	private final List<Violation> violations;

	public ApiException(ErrorCode errorCode, String message) {
		this(errorCode, message, List.of());
	}

	public ApiException(ErrorCode errorCode, String message, List<Violation> violations) {
		super(message);
		this.errorCode = errorCode;
		this.violations = List.copyOf(violations);
	}

	public ErrorCode getErrorCode() {
		return errorCode;
	}

	public List<Violation> getViolations() {
		return violations;
	}

}
