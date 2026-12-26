package com.simplyslides.draft;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 메모 초안만의 상한. 값은 application.properties의 app.draft.* 한 곳에 있다(이유도 거기 적었다).
 * 동시 실행 수와 시간 상한은 LLM을 부르는 기능이 함께 쓰는 값이라 app.llm.*(LlmProperties)에 있다.
 *
 * @param dailyLimitPerIp IP 하나가 하루에 만들 수 있는 횟수. 넘으면 429 RATE_LIMITED
 * @param dailyLimitTotal 서비스 전체가 하루에 만들 수 있는 횟수. 넘으면 503 DRAFT_DAILY_LIMIT
 */
@ConfigurationProperties("app.draft")
public record DraftProperties(int dailyLimitPerIp, int dailyLimitTotal) {
}
