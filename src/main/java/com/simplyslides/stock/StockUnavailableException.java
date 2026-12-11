package com.simplyslides.stock;

import java.time.Duration;

import org.jspecify.annotations.Nullable;

/**
 * 지금은 Pixabay에서 답을 받을 수 없다(시간 초과, 오류 응답, 한도 초과, API 키 없음).
 * message는 로그에 남기는 짧은 이유다. Pixabay에 보낸 주소(API 키가 들어 있다)를 넣지 않는다.
 */
public class StockUnavailableException extends RuntimeException {

	private final @Nullable Duration retryAfter;

	StockUnavailableException(String reason) {
		this(reason, null);
	}

	/** @param retryAfter Pixabay가 알려 준 "한도가 다시 열릴 때까지 남은 시간"(429를 받았거나 그 뒤 쉬는 중일 때만) */
	StockUnavailableException(String reason, @Nullable Duration retryAfter) {
		super(reason);
		this.retryAfter = retryAfter;
	}

	public @Nullable Duration retryAfter() {
		return retryAfter;
	}

}
