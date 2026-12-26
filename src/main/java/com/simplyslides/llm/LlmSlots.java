package com.simplyslides.llm;

import java.util.concurrent.Semaphore;

import org.springframework.stereotype.Component;

/**
 * 동시에 LLM을 부르는 요청의 자리. LLM을 부르는 기능이 모두 이 자리를 함께 쓴다.
 * 이 상한이 지키는 것은 "LLM의 답을 기다리며 묶인 요청 스레드의 수"다. 기능마다 따로 두면 기능을 더할 때마다 그 수가 늘어난다.
 * 기다리는 줄이 없다. 사용자가 화면 앞에서 기다리는 요청이라 줄에 세워 두면 시간 상한만 넘긴다.
 */
@Component
public class LlmSlots {

	private final Semaphore slots;

	LlmSlots(LlmProperties properties) {
		this.slots = new Semaphore(properties.concurrency());
	}

	/** 자리를 잡는다. 없으면 기다리지 않고 false다. 잡았으면 반드시 release로 돌려준다(finally). */
	public boolean tryAcquire() {
		return slots.tryAcquire();
	}

	public void release() {
		slots.release();
	}

}
