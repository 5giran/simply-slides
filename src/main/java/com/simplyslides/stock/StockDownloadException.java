package com.simplyslides.stock;

/**
 * Pixabay 이미지 서버에서 사진을 내려받지 못했다(허용하지 않는 주소, 시간 초과, 크기 초과, 오류 응답).
 * message는 로그에 남기는 짧은 이유다.
 */
public class StockDownloadException extends RuntimeException {

	private final boolean gone;

	StockDownloadException(String reason, boolean gone) {
		super(reason);
		this.gone = gone;
	}

	/** 이미지 서버가 4xx로 답했다. 주소가 죽었다는 뜻이라서, 캐시에 둔 이 주소를 더 쓰면 안 된다. */
	public boolean gone() {
		return gone;
	}

}
