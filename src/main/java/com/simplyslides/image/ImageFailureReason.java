package com.simplyslides.image;

/**
 * 덱 이미지가 FAILED가 된 이유. docs/api.md "이미지 실패 이유" 표와 같다.
 * HTTP 에러가 아니다. 처리는 비동기라서, 화면은 상태 조회 응답의 failureReason으로 이유를 안다.
 */
public enum ImageFailureReason {

	PIXEL_LIMIT_EXCEEDED, UNSUPPORTED_FORMAT, DECODE_FAILED,
	// 아래 둘은 서버가 파일을 내려받는 가져오기(Pixabay, URL)에서 쓴다.
	DOWNLOAD_FAILED, BLOCKED_ADDRESS,
	PROCESSING_TIMEOUT

}
