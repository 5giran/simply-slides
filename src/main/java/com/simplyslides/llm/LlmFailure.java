package com.simplyslides.llm;

/**
 * LLM 호출이 실패했다. 알려 주는 것은 "시간 안에 답하지 않았는가" 하나다.
 * 어떤 에러 코드와 문장으로 답할지는 부른 기능이 정한다(같은 실패라도 기능마다 할 말이 다르다).
 * 원래 예외를 원인(cause)으로 담지 않는다. OpenAI의 오류 메시지에는 API 키의 일부나 요청 내용이 들어 있을 수 있어서,
 * 이 예외가 어디에 찍혀도 따라 나오지 않게 한다.
 */
public class LlmFailure extends RuntimeException {

	private final boolean timedOut;

	LlmFailure(boolean timedOut) {
		super(timedOut ? "LLM이 시간 안에 답하지 않음" : "LLM 호출 실패");
		this.timedOut = timedOut;
	}

	public boolean timedOut() {
		return timedOut;
	}

}
