package com.simplyslides.deck;

import java.time.Instant;
import java.util.List;

import com.simplyslides.image.ImageView;

/**
 * 편집 화면이 받는 덱 전체. 토큰이나 그 해시는 들어 있지 않다.
 */
public record DeckView(String title, Theme theme, long version, Instant createdAt, Instant updatedAt, List<SlideView> slides,
		List<ImageView> images) {
}
