package com.simplyslides.slide;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 슬라이드 내용(SlideContent) ↔ JSON.
 * 요청의 content → 레이아웃에 맞는 record → 규칙 검사 → 저장용 JSON 문자열.
 * 글자는 어느 단계에서도 HTML로 해석하거나 바꾸지 않는다. 받은 문자열 그대로 저장한다.
 */
public final class SlideContents {

	// 저장 안전용 상한(제품 규칙이 아니다). 슬라이드 한 장의 내용 JSON이 이보다 길면 거부한다.
	public static final int MAX_JSON_CHARS = 50_000;

	// 내용은 글자와 숫자뿐이라 기본 설정의 변환기 하나면 된다. 스레드에 안전해서 함께 쓴다.
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private SlideContents() {
	}

	/** 요청의 content를 레이아웃의 모양으로 읽고 규칙을 검사한다. 통과한 내용만 돌려준다. */
	public static SlideContent parse(Layout layout, JsonNode rawContent) {
		SlideContent content = read(layout, rawContent);
		LayoutRules.check(content);
		return content;
	}

	/** 저장된 JSON을 다시 읽는다(이미 검증된 내용이라 규칙을 다시 검사하지 않는다). */
	public static SlideContent fromJson(Layout layout, String json) {
		return JSON.readValue(json, layout.contentType());
	}

	public static String toJson(SlideContent content) {
		String json = JSON.writeValueAsString(content);
		if (json.length() > MAX_JSON_CHARS) {
			throw new ApiException(ErrorCode.VALIDATION_FAILED, "슬라이드 한 장의 내용이 너무 깁니다.");
		}
		return json;
	}

	private static SlideContent read(Layout layout, JsonNode rawContent) {
		if (rawContent == null || !rawContent.isObject()) {
			throw new ApiException(ErrorCode.VALIDATION_FAILED, "content는 JSON 객체여야 합니다.");
		}
		try {
			return JSON.treeToValue(rawContent, layout.contentType());
		}
		catch (JacksonException e) {
			// 칸의 타입이 틀린 경우(예: members가 배열이 아님). 내부 예외 메시지는 응답에 넣지 않는다.
			throw new ApiException(ErrorCode.VALIDATION_FAILED, "content의 형식이 레이아웃과 맞지 않습니다.");
		}
	}

}
