package com.simplyslides.slide;

import tools.jackson.databind.json.JsonMapper;

/**
 * 슬라이드 내용(SlideContent) ↔ 저장용 JSON 문자열.
 */
public final class SlideContents {

	// 내용은 글자와 숫자뿐이라 기본 설정의 변환기 하나면 된다. 스레드에 안전해서 함께 쓴다.
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private SlideContents() {
	}

	public static String toJson(SlideContent content) {
		return JSON.writeValueAsString(content);
	}

}
