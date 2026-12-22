package com.simplyslides.support;

import java.time.Duration;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * 앱이 진짜 OpenAI 대신 가짜 LLM을 부르게 한다. 메모 초안 테스트가 TestcontainersConfiguration과 함께 가져다 쓴다.
 * 바꾸는 것은 주소와 키, 그리고 시간 상한이다(요청 전체 20초 → 3초, 첫 호출 12초 → 2초. 테스트가 실제로 20초를 기다리지 않게).
 * 나머지 설정(자동 재시도 0, 동시 실행 2)은 운영 값 그대로다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class FakeLlmConfiguration {

	/** 요청 전체의 시간 상한(app.draft.timeout). */
	public static final Duration TIMEOUT = Duration.ofSeconds(3);

	/** 첫 호출의 시간 상한(app.draft.first-call-timeout). */
	public static final Duration FIRST_CALL_TIMEOUT = Duration.ofSeconds(2);

	/** 가짜 서버가 "시간 안에 답하지 않는" 경우를 만들 때 쓰는 지연. 요청 전체의 시간 상한보다 길다. */
	public static final Duration TOO_SLOW = Duration.ofSeconds(6);

	// 테스트 컨텍스트가 닫힐 때 서버도 닫힌다(close).
	@Bean
	FakeLlm fakeLlm() {
		return new FakeLlm();
	}

	@Bean
	DynamicPropertyRegistrar llmProperties(FakeLlm llm) {
		return registry -> {
			registry.add("spring.ai.openai.base-url", llm::baseUrl);
			registry.add("spring.ai.openai.api-key", () -> FakeLlm.API_KEY);
			registry.add("app.draft.timeout", () -> TIMEOUT.toSeconds() + "s");
			registry.add("app.draft.first-call-timeout", () -> FIRST_CALL_TIMEOUT.toSeconds() + "s");
		};
	}

}
