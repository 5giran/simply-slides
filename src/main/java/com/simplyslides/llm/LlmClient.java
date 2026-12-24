package com.simplyslides.llm;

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

/**
 * LLM을 부르는 곳은 여기 하나다. Spring AI의 타입은 이 클래스 밖으로 나가지 않는다(연결 방법을 바꿔도 이 파일만 바뀐다).
 * - 한 번 부르면 한 번만 나간다. 자동 재시도는 설정에서 껐다(spring.ai.openai.max-retries=0). 다시 부를지는 부른 기능이 정한다.
 * - 호출마다 시간 상한을 받는다. 연결부터 응답을 다 받을 때까지의 시간이다.
 * - 사용자의 글은 지시(system)에 섞지 않고 자료(user)로 따로 보낸다.
 * - 실패하면 예외의 종류만 남긴다. 예외 메시지는 로그에도 응답에도 옮기지 않는다
 *   (OpenAI의 오류 메시지에는 API 키의 일부나 요청 내용이 들어 있을 수 있다).
 */
@Component
public class LlmClient {

	private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

	/**
	 * 기능 하나가 LLM에 시키는 일.
	 *
	 * @param instructions 지시. 요청마다 같다
	 * @param material 사용자의 글(메모, 장의 글). 지시와 따로 간다
	 * @param outputSchema 출력 형식(JSON 스키마). LLM은 이 모양으로만 답한다(구조화 출력)
	 * @param maxOutputTokens 출력 토큰의 상한. null이면 설정의 기본값(spring.ai.openai.chat.max-completion-tokens)
	 */
	public record Task(String instructions, String material, String outputSchema, @Nullable Integer maxOutputTokens) {
	}

	/** LLM의 답 하나. text는 모델이 쓴 글자 그대로다(검사 전). 답을 거부했거나 비었으면 null이다. */
	public record Completion(@Nullable String text, int inputTokens, int outputTokens) {
	}

	private final OpenAiChatModel chatModel;

	private final boolean hasKey;

	LlmClient(OpenAiChatModel chatModel, @Value("${spring.ai.openai.api-key:}") String apiKey) {
		this.chatModel = chatModel;
		this.hasKey = !apiKey.isBlank();
	}

	/** API 키가 있는가. 없으면 부르지 않는다(빈 키로 부르면 인증 없는 요청이 나가서 401을 받는다). */
	public boolean hasKey() {
		return hasKey;
	}

	/** 첫 요청: 지시 + 사용자의 글. 실패하면 LlmFailure. */
	public Completion ask(Task task, Duration timeout) {
		return call(task, List.of(new SystemMessage(task.instructions()), new UserMessage(task.material())), timeout);
	}

	/** 다시 요청: 지시 + 사용자의 글 + 방금 출력 + 어긴 곳과 이유를 알리는 글. 실패하면 LlmFailure. */
	public Completion askAgain(Task task, @Nullable String rejectedOutput, String retryNote, Duration timeout) {
		List<Message> messages = new ArrayList<>();
		messages.add(new SystemMessage(task.instructions()));
		messages.add(new UserMessage(task.material()));
		if (rejectedOutput != null && !rejectedOutput.isBlank()) {
			messages.add(new AssistantMessage(rejectedOutput));
		}
		messages.add(new UserMessage(retryNote));
		return call(task, messages, timeout);
	}

	private Completion call(Task task, List<Message> messages, Duration timeout) {
		// 모델 ID, 추론 강도, 출력 토큰 상한의 기본값은 설정(spring.ai.openai.chat.*)에서 온다. 여기서는 호출마다 달라지는 것만 준다.
		// 기본 옵션을 복사해 고친다(mutate). 새로 만든 옵션(builder)을 주면 설정값이 아니라 라이브러리의 기본 모델로 나간다.
		OpenAiChatOptions.Builder options = chatModel.getOptions()
			.mutate()
			.responseFormat(ResponseFormat.builder()
				.type(ResponseFormat.Type.JSON_SCHEMA)
				.jsonSchema(task.outputSchema())
				.strict(true)
				.build())
			.timeout(timeout);
		if (task.maxOutputTokens() != null) {
			options.maxCompletionTokens(task.maxOutputTokens());
		}
		ChatResponse response;
		try {
			response = chatModel.call(new Prompt(messages, options.build()));
		}
		catch (RuntimeException failed) {
			if (isTimeout(failed)) {
				log.warn("LLM이 {}ms 안에 답하지 않음", timeout.toMillis());
				throw new LlmFailure(true);
			}
			// 예: InternalServerException(5xx), RateLimitException(429), UnauthorizedException(키가 틀림), OpenAIIoException(연결 실패)
			log.warn("LLM 호출 실패: {}", failed.getClass().getSimpleName());
			throw new LlmFailure(false);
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
