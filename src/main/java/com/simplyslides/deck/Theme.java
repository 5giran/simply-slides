package com.simplyslides.deck;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.common.error.Violation;

/**
 * 슬라이드 테마의 목록. 덱 하나에 하나다(deck.theme에 이름을 글자로 저장한다).
 * 서버는 "어떤 테마가 있는가"만 안다. 색 값은 화면의 css/slide.css 한 곳에 있다.
 * 테마를 더할 때 고칠 곳: 여기(이름), css/slide.css(색 값 한 벌), js/deck-theme.js(고르기 창의 이름).
 * 세 목록이 같은지는 src/test/js/deck-theme.test.js가 확인한다.
 */
public enum Theme {

	// 흰 바탕. 테마가 하나뿐이던 때의 모습이다.
	LIGHT,
	// 검은 바탕.
	DARK;

	/** 새 덱의 테마. deck.theme 칸의 기본값(V18)과 같아야 한다. */
	public static final Theme DEFAULT = LIGHT;

	/**
	 * 요청으로 받은 글자를 테마로 바꾼다. 목록에 없으면 400과 이유를 돌려준다(대소문자를 구분한다).
	 * 요청 본문에서 enum으로 바로 받지 않는 이유: 그러면 JSON을 읽는 단계에서 실패해서, 어느 칸이 왜 틀렸는지를 응답에 담지 못한다.
	 */
	public static Theme of(String name) {
		for (Theme theme : values()) {
			if (theme.name().equals(name)) {
				return theme;
			}
		}
		String allowed = Arrays.stream(values()).map(Theme::name).collect(Collectors.joining(", "));
		throw new ApiException(ErrorCode.VALIDATION_FAILED, "테마는 " + allowed + " 중 하나여야 합니다.",
				List.of(new Violation("theme", "UNKNOWN")));
	}

}
