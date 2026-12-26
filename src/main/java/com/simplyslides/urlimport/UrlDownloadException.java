package com.simplyslides.urlimport;

/**
 * 주소에서 이미지를 내려받지 못했다. message는 로그에 남기는 짧은 이유다(주소의 경로와 쿼리는 넣지 않는다).
 */
public class UrlDownloadException extends RuntimeException {

	private final boolean blockedAddress;

	UrlDownloadException(String reason, boolean blockedAddress) {
		super(reason);
		this.blockedAddress = blockedAddress;
	}

	/** 이름을 푼 IP가 공개 인터넷 주소가 아니어서 연결하지 않았다(BLOCKED_ADDRESS). 아니면 내려받기 실패다(DOWNLOAD_FAILED). */
	public boolean blockedAddress() {
		return blockedAddress;
	}

}
