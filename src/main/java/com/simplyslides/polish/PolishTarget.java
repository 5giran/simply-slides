package com.simplyslides.polish;

import java.util.List;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.common.error.Violation;
import com.simplyslides.slide.Layout;
import com.simplyslides.slide.Slide;
import com.simplyslides.slide.SlideContent;
import com.simplyslides.slide.SlideContent.PhotoText;
import com.simplyslides.slide.SlideContent.Statement;
import com.simplyslides.slide.SlideContents;

/**
 * 다듬을 장 하나. 저장된 장에서 만든다. LLM에 보내는 것은 text뿐이다.
 *
 * @param layout 장의 레이아웃(PolishRules.LAYOUTS 중 하나)
 * @param content 장의 내용. 제안의 첫 장은 여기서 글만 바꾼 것이다
 * @param text 다듬을 글
 */
record PolishTarget(Layout layout, SlideContent content, String text) {

	/**
	 * 이 장을 다듬을 수 있는지 보고, 없으면 400(VALIDATION_FAILED)과 이유를 던진다.
	 * 여기서 걸러진 요청은 LLM까지 가지 않고 하루 횟수에도 들어가지 않는다.
	 */
	static PolishTarget of(Slide slide) {
		if (!PolishRules.LAYOUTS.contains(slide.getLayout())) {
			throw rejected("layout", "NOT_SUPPORTED", "이 레이아웃의 장은 글 다듬기를 쓸 수 없습니다.");
		}
		SlideContent content = SlideContents.fromJson(slide.getLayout(), slide.getContent());
		String text = switch (content) {
			case Statement statement -> statement.text();
			case PhotoText photoText -> photoText.text();
			default -> throw new IllegalStateException("글 다듬기의 대상이 아닌 내용: " + slide.getLayout());
		};
		// 글자는 다듬지 않은 문자열 길이로 센다. 화면(slide-polish.js)도 같은 방법으로 센다.
		if (text == null || text.length() < PolishRules.MIN_TEXT_CHARS) {
			throw rejected("text", "TOO_SHORT", "글이 너무 짧아서 다듬을 것이 없습니다.");
		}
		if (text.length() > PolishRules.MAX_TEXT_CHARS) {
			throw rejected("text", "TOO_LONG", "글이 너무 길어서 다듬을 수 없습니다.");
		}
		return new PolishTarget(slide.getLayout(), content, text);
	}

	/** 같은 레이아웃이고 글만 바꾼 내용. 사진+글의 사진(고른 영역 포함)은 그대로다. 새로 쓴 글이라 강조는 글 전체로 돌아간다. */
	SlideContent withText(String newText) {
		return switch (content) {
			case Statement statement -> new Statement(newText, null);
			case PhotoText photoText -> new PhotoText(photoText.image(), newText, null);
			default -> throw new IllegalStateException("글 다듬기의 대상이 아닌 내용: " + layout);
		};
	}

	private static ApiException rejected(String field, String reason, String message) {
		return new ApiException(ErrorCode.VALIDATION_FAILED, message, List.of(new Violation(field, reason)));
	}

}
