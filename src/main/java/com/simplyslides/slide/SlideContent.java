package com.simplyslides.slide;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 슬라이드 내용. 레이아웃마다 칸 구성이 달라서 레이아웃 하나에 record 하나를 둔다.
 * sealed: 여기 적힌 record만 이 인터페이스를 구현할 수 있다. 레이아웃이 늘면 컴파일러가 빠진 곳을 알려 준다.
 * 비어 있는 선택 칸(null)은 JSON에 쓰지 않는다.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public sealed interface SlideContent {

	/** 앞표지: 제목(필수), 부제·발표자·날짜 한 줄(선택) */
	record FrontCover(String title, String subtitle) implements SlideContent {
	}

	/** 뒷표지: 마무리 문장(필수), 연락처 한 줄(선택) */
	record BackCover(String message, String contact) implements SlideContent {
	}

}
