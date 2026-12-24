package com.simplyslides.deck;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

/**
 * 기록은 요청의 본래 일이 아니다. 기록하지 못해도 조회와 편집은 그대로 처리되어야 한다.
 * DB 없이 확인한다(가짜 저장소가 예외를 던진다).
 */
class DeckUsageRecorderTests {

	DeckRepository decks = mock(DeckRepository.class);

	DeckUsageRecorder recorder = new DeckUsageRecorder(decks, new DeckProperties(Duration.ofDays(1), null));

	@Test
	void 기록에_실패해도_예외를_던지지_않는다() {
		when(decks.recordUse(anyLong(), any(), any())).thenThrow(new QueryTimeoutException("잠금을 기다리다 시간 초과"));

		assertThatCode(() -> recorder.record(7, Instant.now().minus(Duration.ofDays(3)))).doesNotThrowAnyException();

		verify(decks).recordUse(eq(7L), any(), any());
	}

	@Test
	void 간격_안에_기록한_덱이면_DB를_부르지_않는다() {
		recorder.record(7, Instant.now().minus(Duration.ofHours(23)));

		verify(decks, never()).recordUse(anyLong(), any(), any());
	}

}
