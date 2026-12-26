package com.simplyslides.polish;

import java.time.Duration;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.llm.LlmClient;
import com.simplyslides.llm.LlmClient.Completion;
import com.simplyslides.llm.LlmClient.Task;
import com.simplyslides.llm.LlmFailure;
import com.simplyslides.llm.LlmProperties;

/**
 * 글 다듬기가 LLM에 시키는 일. 실제 호출은 LlmClient가 한다(메모 초안과 같은 연결이다).
 * 여기서 정하는 것은 두 가지다: 무엇을 보내는가(지시와 출력 형식은 PolishPrompt, 자료는 장의 글, 출력 토큰 상한),
 * 실패했을 때 다듬기의 어떤 에러로 답하는가(시간 초과는 POLISH_TIMEOUT, 그 밖은 POLISH_UNAVAILABLE).
 */
@Component
class PolishLlmClient {

	private final LlmClient llm;

	private final PolishPrompt prompt;

	private final PolishProperties properties;

	private final LlmProperties limits;

	PolishLlmClient(LlmClient llm, PolishPrompt prompt, PolishProperties properties, LlmProperties limits) {
		this.llm = llm;
		this.prompt = prompt;
		this.properties = properties;
		this.limits = limits;
	}

	boolean hasKey() {
		return llm.hasKey();
	}

	/** 첫 요청: 지시 + 장의 글. */
	Completion polish(String text, Duration timeout) {
		try {
			return llm.ask(task(text), timeout);
		}
		catch (LlmFailure failed) {
			throw error(failed);
		}
	}

	/** 다시 요청: 지시 + 장의 글 + 방금 출력 + 어긴 곳과 이유. */
	Completion repolish(String text, @Nullable String rejectedOutput, List<String> violations, Duration timeout) {
		try {
			return llm.askAgain(task(text), rejectedOutput, prompt.retry(violations), timeout);
		}
		catch (LlmFailure failed) {
			throw error(failed);
		}
	}

	private Task task(String text) {
		return new Task(prompt.instructions(), text, prompt.outputSchema(), properties.maxOutputTokens());
	}

	private ApiException error(LlmFailure failed) {
		if (failed.timedOut()) {
			return new ApiException(ErrorCode.POLISH_TIMEOUT, "제안을 만드는 데 시간이 너무 오래 걸립니다. 잠시 뒤에 다시 시도해 주세요.",
					limits.retryAfter());
		}
		return new ApiException(ErrorCode.POLISH_UNAVAILABLE, "지금은 글 다듬기를 쓸 수 없습니다. 잠시 뒤에 다시 시도해 주세요.",
				limits.retryAfter());
	}

}
