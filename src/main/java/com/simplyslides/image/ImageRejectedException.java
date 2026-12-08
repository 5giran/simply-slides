package com.simplyslides.image;

/** 파일 자체가 문제라서 처리할 수 없다(형식, 손상 등). 다시 시도해도 결과가 같으므로 이유를 남기고 FAILED로 끝낸다. */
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
