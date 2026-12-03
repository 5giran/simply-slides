package com.simplyslides.common.error;

/**
 * 서비스 규칙을 어겼을 때 던지는 예외. 어떤 에러인지는 ErrorCode가 정하고,
 * message는 응답의 detail로 그대로 나가므로 사용자에게 보여도 되는 문장만 넣는다.
 */
public class ApiException extends RuntimeException {

	private final ErrorCode errorCode;

	public ApiException(ErrorCode errorCode, String message) {
		super(message);
		this.errorCode = errorCode;
	}

	public ErrorCode getErrorCode() {
		return errorCode;
	}

}
