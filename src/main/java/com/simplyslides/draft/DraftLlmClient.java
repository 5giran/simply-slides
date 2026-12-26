package com.simplyslides.draft;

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
 * 메모 초안이 LLM에 시키는 일. 실제 호출은 LlmClient가 한다(LLM을 부르는 기능이 함께 쓴다).
 * 여기서 정하는 것은 두 가지다: 무엇을 보내는가(지시와 출력 형식은 DraftPrompt, 자료는 메모),
 * 실패했을 때 초안의 어떤 에러로 답하는가(시간 초과는 DRAFT_TIMEOUT, 그 밖은 DRAFT_UNAVAILABLE).
 */
@Component
class DraftLlmClient {

	private final LlmClient llm;

	private final DraftPrompt prompt;

	private final LlmProperties limits;

	DraftLlmClient(LlmClient llm, DraftPrompt prompt, LlmProperties limits) {
		this.llm = llm;
		this.prompt = prompt;
		this.limits = limits;
	}

	boolean hasKey() {
		return llm.hasKey();
	}

	/** 첫 요청: 지시 + 메모. */
	Completion draft(String memo, Duration timeout) {
		try {
			return llm.ask(task(memo), timeout);
		}
		catch (LlmFailure failed) {
			throw error(failed);
		}
	}

	/** 다시 요청: 지시 + 메모 + 방금 출력 + 어긴 곳과 이유. */
	Completion redraft(String memo, @Nullable String rejectedOutput, List<String> violations, Duration timeout) {
		try {
			return llm.askAgain(task(memo), rejectedOutput, prompt.retry(violations), timeout);
		}
		catch (LlmFailure failed) {
			throw error(failed);
		}
	}

	// 출력 토큰의 상한은 설정의 기본값을 쓴다(spring.ai.openai.chat.max-completion-tokens).
	private Task task(String memo) {
		return new Task(prompt.instructions(), memo, prompt.outputSchema(), null);
	}

	private ApiException error(LlmFailure failed) {
		if (failed.timedOut()) {
			return new ApiException(ErrorCode.DRAFT_TIMEOUT, "초안을 만드는 데 시간이 너무 오래 걸립니다. 잠시 뒤에 다시 시도해 주세요.",
					limits.retryAfter());
		}
		return new ApiException(ErrorCode.DRAFT_UNAVAILABLE, "지금은 메모로 시작하기를 쓸 수 없습니다. 잠시 뒤에 다시 시도해 주세요.",
				limits.retryAfter());
	}

}
