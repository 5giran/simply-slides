package com.simplyslides.deck;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 덱의 마지막 사용 시각 기록과 오래 쓰이지 않은 덱 정리의 설정. 값은 application.properties의 app.deck.* 한 곳에 있다(이유도 거기 적었다).
 *
 * @param usageRecordInterval 마지막 사용 시각을 기록하는 간격. 덱 하나에 이 시간에 한 번만 DB에 쓴다
 * @param cleanup 예약 정리가 지우는 기준
 */
@ConfigurationProperties("app.deck")
public record DeckProperties(Duration usageRecordInterval, Cleanup cleanup) {

	/**
	 * 정리가 도는 간격(app.deck.cleanup.interval)은 여기 없다. @Scheduled가 설정에서 바로 읽는다(DeckCleanupJob).
	 *
	 * @param enabled 꺼져 있으면 예약 작업은 돌아도 아무것도 지우지 않는다
	 * @param unusedAfter 마지막으로 쓰인 뒤 이 시간이 지난 덱을 지운다(실제 기준은 여기에 usageRecordInterval을 더한 시간이다)
	 * @param batchSize 한 번 실행에 지우는 덱 수의 상한
	 */
	public record Cleanup(boolean enabled, Duration unusedAfter, int batchSize) {
	}

}
