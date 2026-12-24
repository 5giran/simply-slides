package com.simplyslides.deck;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 덱의 마지막 사용 시각 기록 설정. 값은 application.properties의 app.deck.* 한 곳에 있다(이유도 거기 적었다).
 *
 * @param usageRecordInterval 마지막 사용 시각을 기록하는 간격. 덱 하나에 이 시간에 한 번만 DB에 쓴다
 */
@ConfigurationProperties("app.deck")
public record DeckProperties(Duration usageRecordInterval) {
}
