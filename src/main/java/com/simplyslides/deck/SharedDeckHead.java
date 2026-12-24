package com.simplyslides.deck;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.jspecify.annotations.Nullable;

/**
 * 공유 조회의 첫 쿼리 결과: 덱 한 건과 "이 덱 이미지의 마지막 상태 변경 시각".
 * 이 두 값만으로 ETag를 만든다. 슬라이드를 읽기 전에 304인지 판단할 수 있다.
 *
 * @param imagesChangedAt 덱 이미지가 하나도 없으면 null
 */
public record SharedDeckHead(long id, String title, Theme theme, long version, @Nullable Instant imagesChangedAt) {

	/**
	 * "{덱 버전}-{이미지 마지막 상태 변경 시각(마이크로초)}".
	 * 덱 버전만 쓰지 않는 이유: 이미지 처리가 끝나도 덱 버전은 오르지 않는다(편집 중 저장이 412가 되지 않게).
	 * 그런데 공유 화면에 보이는 내용은 달라지므로(처리 중 → 이미지), 이미지 쪽 변화를 따로 ETag에 넣는다.
	 * 테마는 따로 넣지 않는다. 테마를 바꾸는 요청이 덱 버전을 올린다(DeckService.update).
	 */
	public String etag() {
		long imagesChangedAtMicros = imagesChangedAt == null ? 0
				: ChronoUnit.MICROS.between(Instant.EPOCH, imagesChangedAt);
		return "\"" + version + "-" + imagesChangedAtMicros + "\"";
	}

}
