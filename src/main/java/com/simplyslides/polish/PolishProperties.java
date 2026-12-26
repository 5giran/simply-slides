package com.simplyslides.polish;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 글 다듬기만의 상한. 값은 application.properties의 app.polish.* 한 곳에 있다(이유도 거기 적었다).
 * 동시 실행 수와 시간 상한은 LLM을 부르는 기능이 함께 쓰는 값이라 app.llm.*(LlmProperties)에 있다.
 *
 * @param dailyLimitPerIp IP 하나가 하루에 다듬을 수 있는 횟수. 넘으면 429 RATE_LIMITED
 * @param dailyLimitTotal 서비스 전체가 하루에 다듬을 수 있는 횟수. 넘으면 503 POLISH_DAILY_LIMIT
 * @param maxOutputTokens LLM 호출 한 번의 출력 토큰 상한
 */
@ConfigurationProperties("app.polish")
public record PolishProperties(int dailyLimitPerIp, int dailyLimitTotal, int maxOutputTokens) {
}
