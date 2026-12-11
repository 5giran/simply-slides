package com.simplyslides.image;

/**
 * 파일을 처리할 수 없다(형식, 손상, 내려받기 실패 등). 서버 쪽 장애가 아니라서 이유를 남기고 FAILED로 끝낸다.
 * 화면은 이 이유로 안내를 고른다.
 */
class ImageRejectedException extends RuntimeException {

	private final ImageFailureReason reason;

	ImageRejectedException(ImageFailureReason reason, String message) {
		super(message);
		this.reason = reason;
	}

	ImageFailureReason reason() {
		return reason;
	}

}
