package com.simplyslides.llm;

import java.time.Duration;
import java.time.ZoneId;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * LLM 호출의 상한. LLM을 부르는 기능(메모 초안, 글 다듬기)이 모두 이 값을 쓴다.
 * 값은 application.properties의 app.llm.* 한 곳에 있다(이유도 거기 적었다). 기능마다 다른 값(하루 횟수)은 기능의 설정에 있다.
 *
 * @param concurrency 동시에 LLM을 부르는 요청 수. 기능을 합쳐서 센다. 넘으면 기다리지 않고 503 QUEUE_FULL
 * @param timeout 요청 하나가 LLM에 쓰는 시간의 상한(호출 두 번의 합)
 * @param firstCallTimeout 첫 호출의 시간 상한. 남은 시간(timeout - 첫 호출에 쓴 시간)이 다시 요청의 상한이다
 * @param dayZone "하루"가 바뀌는 시간대. 이 시간대의 자정에 하루 횟수가 0이 된다
 * @param retryAfter LLM을 쓸 수 없거나 자리가 없을 때 응답의 Retry-After
 */
@ConfigurationProperties("app.llm")
public record LlmProperties(int concurrency, Duration timeout, Duration firstCallTimeout, ZoneId dayZone,
		Duration retryAfter) {
}
