package com.simplyslides.stock;

import org.jspecify.annotations.Nullable;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;

/**
 * 정규화한 검색어와 페이지. 캐시의 키이자 Pixabay에 보내는 값이다.
 * 정규화: 앞뒤 공백 제거, 연속 공백을 하나로, 소문자. " Cat  " 과 "cat"이 같은 검색이 된다.
 * 범위 검사도 여기서 한다(docs/spec.md "무료 소재 검색"). 범위 밖이면 Pixabay를 부르기 전에 400이다.
 */
public record SearchQuery(String text, int page) {

	// Pixabay가 받는 검색어 길이의 상한.
	static final int MAX_LENGTH = 100;

	// Pixabay는 검색어 하나에 500장까지만 준다(한 페이지 20장 x 25쪽).
	static final int MAX_PAGE = 25;

	public static SearchQuery of(@Nullable String rawText, int page) {
		String text = normalize(rawText == null ? "" : rawText);
		// 글자 수는 코드 포인트로 센다(이모지 하나를 둘로 세지 않는다).
		int length = text.codePointCount(0, text.length());
		if (length < 1 || length > MAX_LENGTH) {
			throw new ApiException(ErrorCode.VALIDATION_FAILED, "검색어는 1~%d자여야 합니다.".formatted(MAX_LENGTH));
		}
		if (page < 1 || page > MAX_PAGE) {
			throw new ApiException(ErrorCode.VALIDATION_FAILED, "페이지는 1~%d이어야 합니다.".formatted(MAX_PAGE));
		}
		return new SearchQuery(text, page);
	}

	static String normalize(String rawText) {
		// \s는 영문 공백류만 본다. 한글 자판에서 들어오는 전각 공백(U+3000) 등도 공백으로 보려고 유니코드 공백 전체(\p{Z})를 더한다.
		return rawText.replaceAll("[\\s\\p{Z}]+", " ").strip().toLowerCase(java.util.Locale.ROOT);
	}

	/** Pixabay는 검색어의 언어를 따로 받는다. 한글이 한 글자라도 있으면 한국어로 찾는다. */
	public String lang() {
		boolean hasHangul = text.codePoints()
			.anyMatch(codePoint -> Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HANGUL);
		return hasHangul ? "ko" : "en";
	}

}
