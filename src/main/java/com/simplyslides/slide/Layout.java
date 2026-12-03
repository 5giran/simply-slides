package com.simplyslides.slide;

/**
 * 레이아웃 8종 (docs/spec.md "슬라이드와 레이아웃").
 */
public enum Layout {

	// 구조
	FRONT_COVER, BACK_COVER, TEAM, AGENDA,
	// 강조
	STATEMENT, FULL_PHOTO, PHOTO_TEXT, BIG_NUMBER;

	/** 앞·뒤표지는 덱마다 하나씩 고정이다. 만들거나 지우거나 옮길 수 없다. */
	public boolean isCover() {
		return this == FRONT_COVER || this == BACK_COVER;
	}

}
