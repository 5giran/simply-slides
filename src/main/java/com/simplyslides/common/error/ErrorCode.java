package com.simplyslides.common.error;

import org.springframework.http.HttpStatus;

/**
 * 에러 응답의 code 값과 HTTP 상태. docs/api.md "에러 코드" 표와 1:1이다(ErrorCodeTests가 확인한다).
 * 화면은 이 이름으로 분기하므로, 이름을 바꾸면 API가 바뀌는 것이다.
 */
public enum ErrorCode {

	VALIDATION_FAILED(HttpStatus.BAD_REQUEST),
	LAYOUT_RULE_VIOLATION(HttpStatus.BAD_REQUEST),
	TEAM_MEMBER_LIMIT(HttpStatus.BAD_REQUEST),
	COVER_SLIDE_LOCKED(HttpStatus.BAD_REQUEST),
	INVALID_IMAGE_REFERENCE(HttpStatus.BAD_REQUEST),
	INVALID_CROP(HttpStatus.BAD_REQUEST),
	DECK_LIMIT_EXCEEDED(HttpStatus.BAD_REQUEST),
	FILE_TOO_LARGE(HttpStatus.BAD_REQUEST),
	INVALID_TOKEN(HttpStatus.UNAUTHORIZED),
	NOT_FOUND(HttpStatus.NOT_FOUND),
	IMAGES_PROCESSING(HttpStatus.CONFLICT),
	IMAGE_IN_USE(HttpStatus.CONFLICT),
	UPLOAD_NOT_FOUND(HttpStatus.CONFLICT),
	VERSION_CONFLICT(HttpStatus.PRECONDITION_FAILED),
	UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE),
	PRECONDITION_REQUIRED(HttpStatus.PRECONDITION_REQUIRED),
	RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS),
	QUEUE_FULL(HttpStatus.SERVICE_UNAVAILABLE),
	STOCK_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE),
	DRAFT_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE),
	DRAFT_TIMEOUT(HttpStatus.SERVICE_UNAVAILABLE),
	DRAFT_INVALID(HttpStatus.SERVICE_UNAVAILABLE),
	DRAFT_DAILY_LIMIT(HttpStatus.SERVICE_UNAVAILABLE),
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR);

	private final HttpStatus status;

	ErrorCode(HttpStatus status) {
		this.status = status;
	}

	public HttpStatus status() {
		return status;
	}

}
