package com.simplyslides.pdf;

/** PDF 작업이 FAILED가 된 이유. docs/api.md "PDF 실패 이유" 표와 같다. 화면이 이 이름으로 안내 문장을 고른다. */
public enum PdfFailureReason {

	/** 작업이 기다리거나 그려지는 동안 덱이 바뀌었다. 그리면 예전 버전의 PDF에 새 내용이 들어간다. */
	DECK_CHANGED,
	/** 렌더링이 시간 상한을 넘었다. */
	RENDER_TIMEOUT,
	/** 인쇄 화면이 데이터·글꼴·이미지를 받지 못했거나, Gotenberg나 저장소가 실패했다. 원인은 서버 로그에 있다. */
	RENDER_FAILED,
	/** 대기열이 가득 차서 받지 못했다. */
	QUEUE_FULL,
	/** 서버가 다시 시작되어 끊겼다. */
	INTERRUPTED

}
