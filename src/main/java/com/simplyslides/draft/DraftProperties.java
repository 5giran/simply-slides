package com.simplyslides.draft;

import java.time.Duration;
import java.time.ZoneId;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 메모 초안의 상한. 값은 application.properties의 app.draft.* 한 곳에 있다(이유도 거기 적었다).
 *
 * @param concurrency 동시에 LLM을 부르는 요청 수. 넘으면 기다리지 않고 503 QUEUE_FULL
 * @param timeout 요청 하나가 LLM에 쓰는 시간의 상한(호출 두 번의 합)
 * @param firstCallTimeout 첫 호출의 시간 상한. 남은 시간(timeout - 첫 호출에 쓴 시간)이 다시 요청의 상한이다
 * @param dailyLimitPerIp IP 하나가 하루에 만들 수 있는 횟수. 넘으면 429 RATE_LIMITED
 * @param dailyLimitTotal 서비스 전체가 하루에 만들 수 있는 횟수. 넘으면 503 DRAFT_DAILY_LIMIT
 * @param dayZone "하루"가 바뀌는 시간대. 이 시간대의 자정에 횟수가 0이 된다
 * @param retryAfter LLM을 쓸 수 없거나 자리가 없을 때 응답의 Retry-After
 */
@ConfigurationProperties("app.draft")
public record DraftProperties(int concurrency, Duration timeout, Duration firstCallTimeout, int dailyLimitPerIp,
		int dailyLimitTotal, ZoneId dayZone, Duration retryAfter) {
}
