package com.simplyslides.polish;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.Violation;
import com.simplyslides.slide.Layout;
import com.simplyslides.slide.LayoutRules;
import com.simplyslides.slide.SlideContent;
import com.simplyslides.slide.SlideContent.Statement;
import com.simplyslides.slide.SlideContents;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * LLM의 출력을 검사하고, 통과한 글로 제안의 장을 만든다. 출력은 믿지 않는 입력이다.
 * LLM이 돌려주는 것은 글자뿐이다(texts 1~2개). 장의 모양(레이아웃, 사진)은 여기서 정한다.
 * 검사하는 것:
 * - 글이 1~MAX_TEXTS개이고 빈 글이 없는가
 * - 글마다 원문보다 짧은가(같은 글을 그대로 돌려준 것도 여기서 걸린다)
 * - 원문에 없는 숫자가 생기지 않았는가
 * - 만든 장이 사람이 만든 슬라이드와 같은 규칙(LayoutRules)과 저장 길이 상한을 통과하는가
 * 검사하지 못하는 것: 뜻이 바뀌지 않았는가, 원문에 없는 낱말이나 주장이 생기지 않았는가, 한글로 쓴 수("두 배")가 바뀌지 않았는가.
 * 문장을 줄이면 낱말이 바뀌는 것이 정상이라, 낱말을 비교해서는 "줄였다"와 "지어냈다"를 가를 수 없다.
 * 그래서 결과는 제안이고, 사용자가 원문과 나란히 보고 받아들일 때만 저장된다(저장은 슬라이드 수정·추가 API가 한다).
 */
final class PolishOutput {

	/** 제안의 장 하나. 슬라이드 수정·추가 요청의 본문과 같은 모양이다. */
	record SuggestedSlide(Layout layout, SlideContent content) {
	}

	/** 검사 결과. 어긴 것이 하나라도 있으면 slides는 없다. */
	record Result(@Nullable List<SuggestedSlide> slides, List<String> violations) {

		boolean isValid() {
			return slides != null;
		}

	}

	private static final JsonMapper JSON = JsonMapper.builder().build();

	// 자릿수 쉼표: 숫자 사이에 낀 쉼표. "1,200"과 "1200"을 같은 숫자로 본다.
	private static final Pattern DIGIT_GROUPING = Pattern.compile("(?<=[0-9]),(?=[0-9])");

	// 숫자의 묶음: 이어진 아라비아 숫자(0~9). 점으로 이어진 것("3.5", "2026.01.05")은 통째로 한 묶음이다.
	private static final Pattern NUMBER = Pattern.compile("[0-9]+(?:\\.[0-9]+)*");

	private PolishOutput() {
	}

	/**
	 * 어긴 곳과 이유는 "texts[1]: NOT_SHORTER"처럼 위치와 이유 코드로만 적는다.
	 * 출력의 글자(장의 글에서 온 내용)는 넣지 않는다. 이 문자열은 로그와 다음 요청에 들어간다.
	 */
	static Result parse(PolishTarget target, @Nullable String output) {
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
		JsonNode rawTexts = root.path("texts");
		if (!rawTexts.isArray() || rawTexts.isEmpty()) {
			return invalid(List.of("texts: REQUIRED"));
		}
		if (rawTexts.size() > PolishRules.MAX_TEXTS) {
			return invalid(List.of("texts: TOO_MANY"));
		}

		Set<String> originalNumbers = numbersOf(target.text());
		List<String> violations = new ArrayList<>();
		List<SuggestedSlide> slides = new ArrayList<>();
		for (int i = 0; i < rawTexts.size(); i++) {
			String at = "texts[" + i + "]";
			String text = rawTexts.get(i).isString() ? rawTexts.get(i).stringValue().strip() : "";
			if (text.isEmpty()) {
				violations.add(at + ": REQUIRED");
				continue;
			}
			if (text.length() >= target.text().length()) {
				violations.add(at + ": NOT_SHORTER");
			}
			if (hasNewNumber(originalNumbers, text)) {
				violations.add(at + ": NEW_NUMBER");
			}
			// 첫 장은 원래 장에서 글만 바꾼 것이고, 둘째 장은 한 문장이다.
			SlideContent content = i == 0 ? target.withText(text) : new Statement(text, null);
			Layout layout = i == 0 ? target.layout() : Layout.STATEMENT;
			try {
				// 슬라이드 수정·추가 API가 저장하기 전에 하는 검사와 같다. 여기서 통과한 장은 그 API도 받는다.
				LayoutRules.check(content);
				SlideContents.toJson(content);
				slides.add(new SuggestedSlide(layout, content));
			}
			catch (ApiException rule) {
				if (rule.getViolations().isEmpty()) {
					violations.add(at + ": " + rule.getErrorCode());
				}
				for (Violation violation : rule.getViolations()) {
					violations.add(at + "." + violation.field() + ": " + violation.reason());
				}
			}
		}
		if (!violations.isEmpty()) {
			return invalid(violations);
		}
		return new Result(List.copyOf(slides), List.of());
	}

	/**
	 * 원문에 있는 것으로 보는 숫자들. 자릿수 쉼표는 빼고 본다("1,200"과 "1200"은 같다).
	 * - 묶음 그대로: "42", "3.5", "2026.01.05"
	 * - 점으로 이어진 묶음은 조각도 넣는다: "2026.01.05" → 2026, 1, 5. 날짜를 "1월 5일"로 고쳐 쓴 제안을 막지 않으려는 것이다.
	 *   조각과 정수는 앞의 0을 뗀다("05" → "5"). 소수("0.05")는 통째로 볼 때 0을 떼지 않는다(떼면 0.5와 같아진다).
	 */
	static Set<String> numbersOf(String original) {
		Set<String> found = new HashSet<>();
		Matcher numbers = NUMBER.matcher(DIGIT_GROUPING.matcher(original).replaceAll(""));
		while (numbers.find()) {
			String number = numbers.group();
			found.add(number);
			for (String part : number.split("\\.")) {
				found.add(withoutLeadingZeros(part));
			}
		}
		return found;
	}

	/** 제안에 원문에 없는 숫자가 있는가. 제안의 묶음은 통째로 원문에 있어야 한다("3.5초, 1.2초"에서 "2.3초"를 만들면 걸린다). */
	static boolean hasNewNumber(Set<String> originalNumbers, String suggestion) {
		Matcher numbers = NUMBER.matcher(DIGIT_GROUPING.matcher(suggestion).replaceAll(""));
		while (numbers.find()) {
			String number = numbers.group();
			boolean known = originalNumbers.contains(number)
					|| (!number.contains(".") && originalNumbers.contains(withoutLeadingZeros(number)));
			if (!known) {
				return true;
			}
		}
		return false;
	}

	private static String withoutLeadingZeros(String digits) {
		return digits.replaceFirst("^0+(?=[0-9])", "");
	}

	private static Result invalid(List<String> violations) {
		return new Result(null, List.copyOf(violations));
	}

}
