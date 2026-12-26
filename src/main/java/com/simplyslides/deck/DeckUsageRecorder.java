package com.simplyslides.deck;

import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 덱이 마지막으로 쓰인 시각(deck.last_used_at)을 기록한다. 예약 정리가 이 시각으로 "오래 쓰이지 않은 덱"을 고른다.
 * 부르는 곳은 둘이다: 편집 토큰으로 덱을 찾은 필터(EditTokenAuthenticationFilter)와 공유 조회(ShareController).
 *
 * 덱 하나에 간격(하루)에 한 번만 DB에 쓴다.
 * - 부르는 쪽은 덱을 이미 읽었다. 그때 읽은 시각을 받아서, 기록할지를 DB에 다시 묻지 않고 판단한다.
 *   그래서 그날 이미 기록한 덱의 요청에는 SQL이 하나도 더 붙지 않는다(공유 조회의 304는 쿼리 1개 그대로다).
 * - 기간이 180일이라 하루보다 정밀할 필요가 없다. 기록이 간격만큼 늦을 수 있는 것은 정리가 기준에 간격을 더해서 메운다.
 * 덱 버전은 올리지 않는다. 덱 내용이 바뀐 것이 아니라서, 편집 중인 저장(If-Match)과 공유 조회의 ETag가 그대로여야 한다.
 */
@Component
public class DeckUsageRecorder {

	private static final Logger log = LoggerFactory.getLogger(DeckUsageRecorder.class);

	private final DeckRepository decks;

	private final Duration interval;

	DeckUsageRecorder(DeckRepository decks, DeckProperties properties) {
		this.decks = decks;
		this.interval = properties.usageRecordInterval();
	}

	/**
	 * @param recordedAt 부르는 쪽이 방금 읽은 덱의 마지막 사용 시각
	 */
	public void record(long deckId, Instant recordedAt) {
		Instant now = Instant.now();
		Instant staleBefore = now.minus(interval);
		if (!recordedAt.isBefore(staleBefore)) {
			return;
		}
		try {
			// 같은 조건을 UPDATE 문장에도 담는다. 같은 덱의 요청이 동시에 여럿 와도 고치는 것은 하나다.
			decks.recordUse(deckId, now, staleBefore);
		}
		catch (RuntimeException failed) {
			// 기록은 요청의 본래 일이 아니다. 기록하지 못했다고 조회를 실패시키지 않는다. 시각이 그대로라서 다음 요청이 다시 기록한다.
			log.warn("덱 {}의 마지막 사용 시각을 기록하지 못함. 다음 요청이 다시 기록한다", deckId, failed);
		}
	}

}
