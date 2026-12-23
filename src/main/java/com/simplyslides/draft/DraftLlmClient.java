package com.simplyslides.draft;

import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatModel.ResponseFormat;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;

/**
 * LLM을 부르는 곳은 여기 하나다. Spring AI의 타입은 이 클래스 밖으로 나가지 않는다(연결 방법을 바꿔도 이 파일만 바뀐다).
 * - 한 번 부르면 한 번만 나간다. 자동 재시도는 설정에서 껐다(spring.ai.openai.max-retries=0). 다시 부를지는 DraftService가 정한다.
 * - 호출마다 시간 상한을 받는다. 연결부터 응답을 다 받을 때까지의 시간이다.
 * - 메모는 지시(system)에 섞지 않고 자료(user)로 따로 보낸다.
 * - 실패하면 예외의 종류만 남긴다. 예외 메시지는 로그에도 응답에도 옮기지 않는다
 *   (OpenAI의 오류 메시지에는 API 키의 일부나 요청 내용이 들어 있을 수 있다).
 */
@Component
class DraftLlmClient {

	private static final Logger log = LoggerFactory.getLogger(DraftLlmClient.class);

	/** LLM의 답 하나. text는 모델이 쓴 글자 그대로다(검사 전). 답을 거부했거나 비었으면 null이다. */
	record Completion(@Nullable String text, int inputTokens, int outputTokens) {
	}

	private final OpenAiChatModel chatModel;

	private final DraftPrompt prompt;

	private final DraftProperties properties;

	private final boolean hasKey;

	DraftLlmClient(OpenAiChatModel chatModel, DraftPrompt prompt, DraftProperties properties,
			@Value("${spring.ai.openai.api-key:}") String apiKey) {
		this.chatModel = chatModel;
		this.prompt = prompt;
		this.properties = properties;
		this.hasKey = !apiKey.isBlank();
	}

	/** API 키가 있는가. 없으면 부르지 않는다(빈 키로 부르면 인증 없는 요청이 나가서 401을 받는다). */
	boolean hasKey() {
		return hasKey;
	}

	/** 첫 요청: 지시 + 메모. */
	Completion draft(String memo, Duration timeout) {
		return call(List.of(new SystemMessage(prompt.instructions()), new UserMessage(memo)), timeout);
	}

	/** 다시 요청: 지시 + 메모 + 방금 출력 + 어긴 곳과 이유. */
	Completion redraft(String memo, @Nullable String rejectedOutput, List<String> violations, Duration timeout) {
		List<Message> messages = new ArrayList<>();
		messages.add(new SystemMessage(prompt.instructions()));
		messages.add(new UserMessage(memo));
		if (rejectedOutput != null && !rejectedOutput.isBlank()) {
			messages.add(new AssistantMessage(rejectedOutput));
		}
		messages.add(new UserMessage(prompt.retry(violations)));
		return call(messages, timeout);
	}

	private Completion call(List<Message> messages, Duration timeout) {
		// 모델 ID, 추론 강도, 출력 토큰 상한은 설정(spring.ai.openai.chat.*)에서 온다. 여기서는 호출마다 달라지는 것만 준다.
		// 기본 옵션을 복사해 고친다(mutate). 새로 만든 옵션(builder)을 주면 설정값이 아니라 라이브러리의 기본 모델로 나간다.
		OpenAiChatOptions options = chatModel.getOptions()
			.mutate()
			.responseFormat(ResponseFormat.builder()
				.type(ResponseFormat.Type.JSON_SCHEMA)
				.jsonSchema(prompt.outputSchema())
				.strict(true)
				.build())
			.timeout(timeout)
			.build();
		ChatResponse response;
		try {
			response = chatModel.call(new Prompt(messages, options));
		}
		catch (RuntimeException failed) {
			if (isTimeout(failed)) {
				log.warn("LLM이 {}ms 안에 답하지 않음", timeout.toMillis());
				throw new ApiException(ErrorCode.DRAFT_TIMEOUT, "초안을 만드는 데 시간이 너무 오래 걸립니다. 잠시 뒤에 다시 시도해 주세요.",
						properties.retryAfter());
			}
			// 예: InternalServerException(5xx), RateLimitException(429), UnauthorizedException(키가 틀림), OpenAIIoException(연결 실패)
			log.warn("LLM 호출 실패: {}", failed.getClass().getSimpleName());
			throw new ApiException(ErrorCode.DRAFT_UNAVAILABLE, "지금은 메모로 시작하기를 쓸 수 없습니다. 잠시 뒤에 다시 시도해 주세요.",
					properties.retryAfter());
		}
		String text = response.getResult() == null ? null : response.getResult().getOutput().getText();
		Usage usage = response.getMetadata().getUsage();
		return new Completion(text, orZero(usage.getPromptTokens()), orZero(usage.getCompletionTokens()));
	}

	// 시간 상한에 걸리면 HTTP 클라이언트(OkHttp)가 InterruptedIOException(SocketTimeoutException 포함)을 던지고, SDK가 그것을 감싼다.
	private static boolean isTimeout(Throwable failed) {
		for (Throwable cause = failed; cause != null; cause = cause.getCause()) {
			if (cause instanceof InterruptedIOException) {
				return true;
			}
		}
		return false;
	}

	private static int orZero(@Nullable Integer count) {
		return count == null ? 0 : count;
	}

}
