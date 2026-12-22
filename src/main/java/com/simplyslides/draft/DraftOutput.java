package com.simplyslides.draft;

import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.Nullable;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.Violation;
import com.simplyslides.deck.DeckService;
import com.simplyslides.deck.DeckService.BodySlide;
import com.simplyslides.slide.Layout;
import com.simplyslides.slide.SlideContent;
import com.simplyslides.slide.SlideContents;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * LLM의 출력을 검사한다. 출력은 믿지 않는 입력이다. 사람이 보낸 요청과 같은 문을 지나야 저장된다.
 * - 장 하나의 내용: 슬라이드 추가 API가 쓰는 SlideContents.parse(→ LayoutRules.check)를 그대로 부른다. 초안만의 검사를 따로 두지 않는다.
 * - 초안에만 있는 규칙: 레이아웃은 DraftRules.LAYOUTS 중 하나, 장 수는 1~MAX_SLIDES, 제목은 덱 제목과 같은 길이 상한.
 * 구조화 출력(JSON 스키마)을 쓰므로 실제 모델은 대부분 이 모양으로 답한다. 그래도 여기서 다시 본다.
 * 스키마가 표현하지 못하는 규칙(고른 레이아웃의 필수 칸)이 있고, 모델이 스키마를 지킨다는 보장을 서비스의 규칙으로 삼지 않는다.
 */
final class DraftOutput {

	/** 검증을 통과한 초안. 이 값만 저장으로 간다. */
	record Draft(String title, List<BodySlide> slides) {
	}

	/** 검사 결과. 어긴 것이 하나라도 있으면 draft는 없다(멀쩡한 장만 골라 저장하지 않는다). */
	record Result(@Nullable Draft draft, List<String> violations) {

		boolean isValid() {
			return draft != null;
		}

	}

	// 다시 요청할 때 알려 주는 이유의 수. 끝없이 긴 출력이 와도 다음 요청이 길어지지 않게 한다.
	private static final int MAX_VIOLATIONS = 20;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private DraftOutput() {
	}

	/**
	 * 어긴 곳과 이유는 "slides[1].content.text: REQUIRED"처럼 칸의 위치와 이유 코드로만 적는다.
	 * 출력의 글자(메모에서 온 내용)는 넣지 않는다. 이 문자열은 로그와 다음 요청에 들어간다.
	 */
	static Result parse(@Nullable String output) {
		JsonNode root;
		try {
			root = JSON.readTree(output == null ? "" : output);
		}
		catch (JacksonException notJson) {
			return invalid(List.of("NOT_JSON"));
		}
		if (root == null || !root.isObject()) {
			return invalid(List.of("NOT_JSON"));
		}

		List<String> violations = new ArrayList<>();
		String title = root.path("title").isString() ? root.path("title").stringValue() : null;
		if (title == null || title.isBlank()) {
			violations.add("title: REQUIRED");
		}
		else if (title.length() > DeckService.MAX_TITLE_CHARS) {
			violations.add("title: TOO_LONG");
		}

		JsonNode rawSlides = root.path("slides");
		List<BodySlide> slides = new ArrayList<>();
		if (!rawSlides.isArray() || rawSlides.isEmpty()) {
			violations.add("slides: REQUIRED");
		}
		else if (rawSlides.size() > DraftRules.MAX_SLIDES) {
			violations.add("slides: TOO_MANY");
		}
		else {
			for (int i = 0; i < rawSlides.size(); i++) {
				slide(rawSlides.get(i), "slides[" + i + "]", slides, violations);
			}
		}

		if (!violations.isEmpty()) {
			return invalid(violations);
		}
		return new Result(new Draft(title, List.copyOf(slides)), List.of());
	}

	private static void slide(JsonNode raw, String at, List<BodySlide> slides, List<String> violations) {
		Layout layout = allowedLayout(raw.path("layout"));
		if (layout == null) {
			// 없는 이름, 사진이 필수인 레이아웃, 구성원, 표지가 모두 여기서 걸린다.
			violations.add(at + ".layout: NOT_ALLOWED");
			return;
		}
		try {
			SlideContent content = SlideContents.parse(layout, raw.get("content"));
			// 저장할 때와 같은 길이 검사. 저장 단계(DeckService)까지 가서 실패하면 다시 요청할 기회가 없다.
			SlideContents.toJson(content);
			slides.add(new BodySlide(layout, content));
		}
		catch (ApiException rule) {
			if (rule.getViolations().isEmpty()) {
				violations.add(at + ".content: " + rule.getErrorCode());
			}
			for (Violation violation : rule.getViolations()) {
				violations.add(at + ".content." + violation.field() + ": " + violation.reason());
			}
		}
	}

	private static @Nullable Layout allowedLayout(JsonNode name) {
		if (!name.isString()) {
			return null;
		}
		return DraftRules.LAYOUTS.stream()
			.filter(layout -> layout.name().equals(name.stringValue()))
			.findFirst()
			.orElse(null);
	}

	private static Result invalid(List<String> violations) {
		return new Result(null, violations.stream().limit(MAX_VIOLATIONS).toList());
	}

}
