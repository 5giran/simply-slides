package com.simplyslides.deck;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.simplyslides.slide.Layout;
import com.simplyslides.slide.Slide;

/**
 * 응답에 나가는 슬라이드 한 장.
 * content는 저장할 때 이미 검증한 JSON이라 다시 해석하지 않고 그대로 응답에 넣는다(@JsonRawValue).
 */
public record SlideView(long id, int position, Layout layout, @JsonRawValue String content) {

	public static SlideView of(Slide slide) {
		return new SlideView(slide.getId(), slide.getPosition(), slide.getLayout(), slide.getContent());
	}

}
