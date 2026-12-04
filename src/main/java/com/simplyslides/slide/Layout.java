package com.simplyslides.slide;

/**
 * 레이아웃 8종과 각 레이아웃의 내용 모양 (docs/spec.md "슬라이드와 레이아웃").
 */
public enum Layout {

	// 구조
	FRONT_COVER(SlideContent.FrontCover.class),
	BACK_COVER(SlideContent.BackCover.class),
	TEAM(SlideContent.Team.class),
	AGENDA(SlideContent.Agenda.class),
	// 강조
	STATEMENT(SlideContent.Statement.class),
	FULL_PHOTO(SlideContent.FullPhoto.class),
	PHOTO_TEXT(SlideContent.PhotoText.class),
	BIG_NUMBER(SlideContent.BigNumber.class);

	private final Class<? extends SlideContent> contentType;

	Layout(Class<? extends SlideContent> contentType) {
		this.contentType = contentType;
	}

	/** 요청의 content(JSON)를 이 타입으로 읽는다. */
	public Class<? extends SlideContent> contentType() {
		return contentType;
	}

	/** 앞·뒤표지는 덱마다 하나씩 고정이다. 만들거나 지우거나 옮길 수 없다. */
	public boolean isCover() {
		return this == FRONT_COVER || this == BACK_COVER;
	}

}
