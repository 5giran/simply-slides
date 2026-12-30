package com.simplyslides.slide;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.ErrorCode;
import com.simplyslides.common.error.Violation;

import tools.jackson.databind.json.JsonMapper;

/**
 * Issue #6 완료 조건 중 【단위】: 레이아웃 검증 (docs/acceptance.md 2절 "레이아웃 검증").
 * DB도 Spring도 없이 요청의 content(JSON)만으로 판단한다.
 */
class LayoutRulesTests {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final String IMAGE = "{\"imageId\": 1}";

	@ParameterizedTest(name = "{0}: {2} 칸이 비면 거부")
	@CsvSource(delimiter = '|', textBlock = """
			STATEMENT  | {"text": "  "}                             | text
			FULL_PHOTO | {"caption": "캡션만"}                       | image
			PHOTO_TEXT | {"image": {"imageId": 1}, "text": ""}      | text
			BIG_NUMBER | {"description": "설명만"}                   | number
			""")
	void 강조_레이아웃_4종은_필수_칸이_비면_LAYOUT_RULE_VIOLATION이고_violations에_그_칸이_나온다(Layout layout, String content,
			String emptyField) {
		ApiException rejected = rejected(layout, content);

		assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.LAYOUT_RULE_VIOLATION);
		assertThat(rejected.getErrorCode().status().value()).isEqualTo(400);
		assertThat(rejected.getViolations()).containsExactly(new Violation(emptyField, "REQUIRED"));
	}

	@Test
	void 사진과_글_레이아웃에_사진만_있고_글이_없으면_거부한다() {
		ApiException rejected = rejected(Layout.PHOTO_TEXT, "{\"image\": " + IMAGE + "}");

		assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.LAYOUT_RULE_VIOLATION);
		assertThat(rejected.getViolations()).containsExactly(new Violation("text", "REQUIRED"));
	}

	@Test
	void 큰_숫자는_숫자가_비면_거부하고_설명이_비면_통과한다() {
		assertThat(rejected(Layout.BIG_NUMBER, "{\"number\": \"\", \"description\": \"전년 대비\"}").getErrorCode())
			.isEqualTo(ErrorCode.LAYOUT_RULE_VIOLATION);
		assertAccepted(Layout.BIG_NUMBER, "{\"number\": \"42%\"}");
	}

	@Test
	void 앞표지는_제목이_없으면_거부하고_부제와_배경_사진이_없으면_통과한다() {
		ApiException rejected = rejected(Layout.FRONT_COVER, "{\"subtitle\": \"홍길동 · 2026-12-03\"}");

		assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.LAYOUT_RULE_VIOLATION);
		assertThat(rejected.getViolations()).containsExactly(new Violation("title", "REQUIRED"));
		assertAccepted(Layout.FRONT_COVER, "{\"title\": \"3분기 성과\"}");
	}

	@Test
	void 구성원은_6명이면_통과하고_7명이면_TEAM_MEMBER_LIMIT이다() {
		assertAccepted(Layout.TEAM, team(6));

		ApiException rejected = rejected(Layout.TEAM, team(7));
		assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.TEAM_MEMBER_LIMIT);
		assertThat(rejected.getErrorCode().status().value()).isEqualTo(400);
	}

	@Test
	void 구성원_한_사람에_이름이_없으면_거부한다() {
		ApiException rejected = rejected(Layout.TEAM,
				"{\"members\": [{\"name\": \"김하나\"}, {\"role\": \"디자이너\"}]}");

		assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.LAYOUT_RULE_VIOLATION);
		assertThat(rejected.getViolations()).containsExactly(new Violation("members[1].name", "REQUIRED"));
	}

	@Test
	void 목차_항목이_0개나_8개면_거부하고_1개와_7개는_통과한다() {
		assertThat(rejected(Layout.AGENDA, agenda(0)).getViolations())
			.containsExactly(new Violation("items", "REQUIRED"));
		assertThat(rejected(Layout.AGENDA, agenda(8)).getViolations())
			.containsExactly(new Violation("items", "TOO_MANY"));
		assertAccepted(Layout.AGENDA, agenda(1));
		assertAccepted(Layout.AGENDA, agenda(7));
	}

	// 글자 수는 제품 규칙으로 막지 않는다.
	@Test
	void 글자_수가_1000자인_문장도_통과한다() {
		String sentence = "가".repeat(1000);

		SlideContent content = SlideContents.parse(Layout.STATEMENT,
				JSON.readTree("{\"text\": \"" + sentence + "\"}"));

		assertThat(content).isEqualTo(new SlideContent.Statement(sentence, null));
	}

	@ParameterizedTest(name = "영역 {0} 은 거부")
	@CsvSource(delimiter = '|', textBlock = """
			{"x": -0.1, "y": 0, "width": 0.5, "height": 0.5}
			{"x": 0, "y": 1.2, "width": 0.5, "height": 0.5}
			{"x": 0.6, "y": 0, "width": 0.5, "height": 1}
			{"x": 0, "y": 0, "width": 1, "height": 1.5}
			{"x": 0, "y": 0, "width": 0, "height": 1}
			{"x": 0, "y": 0, "width": 1}
			""")
	void 이미지_영역_좌표가_0과_1_사이를_벗어나면_INVALID_CROP이다(String crop) {
		ApiException rejected = rejected(Layout.FULL_PHOTO, "{\"image\": {\"imageId\": 1, \"crop\": " + crop + "}}");

		assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.INVALID_CROP);
		assertThat(rejected.getErrorCode().status().value()).isEqualTo(400);
	}

	@Test
	void 이미지_영역이_0과_1_사이면_통과한다() {
		assertAccepted(Layout.FULL_PHOTO,
				"{\"image\": {\"imageId\": 1, \"fit\": \"COVER\", \"crop\": {\"x\": 0.1, \"y\": 0, \"width\": 0.9, \"height\": 1}}}");
	}

	// 레이아웃에 없는 칸은 버린다. 레이아웃을 바꾸면 남는 칸이 저장되지 않는다.
	@Test
	void 레이아웃에_없는_칸은_저장되지_않는다() {
		SlideContent content = SlideContents.parse(Layout.STATEMENT,
				JSON.readTree("{\"text\": \"한 문장\", \"caption\": \"예전 레이아웃의 캡션\"}"));

		assertThat(SlideContents.toJson(content)).isEqualTo("{\"text\":\"한 문장\"}");
	}

	// ── 강조 고르기 (docs/acceptance.md 2절 "강조 고르기") ──

	@ParameterizedTest(name = "강조 {0} 은 {1} {2}")
	@CsvSource(delimiter = '|', textBlock = """
			{"field": "caption", "start": 0, "end": 1}  | emphasis.field | UNKNOWN
			{"start": 0, "end": 1}                      | emphasis.field | UNKNOWN
			{"field": "text", "start": 0}               | emphasis       | OUT_OF_RANGE
			{"field": "text", "start": -1, "end": 2}    | emphasis       | OUT_OF_RANGE
			{"field": "text", "start": 2, "end": 2}     | emphasis       | OUT_OF_RANGE
			{"field": "text", "start": 0, "end": 99}    | emphasis       | OUT_OF_RANGE
			{"field": "text", "start": 2, "end": 3}     | emphasis       | OUT_OF_RANGE
			{"field": "text", "start": 3, "end": 4}     | emphasis       | OUT_OF_RANGE
			{"field": "text", "start": 4, "end": 7}     | emphasis       | OUT_OF_RANGE
			""")
	void 강조_범위가_글을_벗어나거나_빈칸뿐이거나_글자를_자르면_거부한다(String emphasis, String field, String reason) {
		// 글: 0매 1출 2빈칸 3~4그림글자(UTF-16 두 칸) 5빈칸 6증 7가
		ApiException rejected = rejected(Layout.STATEMENT, "{\"text\": \"매출 😀 증가\", \"emphasis\": " + emphasis + "}");

		assertThat(rejected.getErrorCode()).isEqualTo(ErrorCode.LAYOUT_RULE_VIOLATION);
		assertThat(rejected.getViolations()).containsExactly(new Violation(field, reason));
	}

	@ParameterizedTest(name = "강조 {0} 은 통과")
	@CsvSource(delimiter = '|', textBlock = """
			null
			{"field": "text", "start": 0, "end": 2}
			{"field": "text", "start": 3, "end": 5}
			{"field": "text", "start": 0, "end": 8}
			""")
	void 강조가_없거나_범위가_맞으면_통과한다(String emphasis) {
		String text = "\"text\": \"매출 😀 증가\", \"emphasis\": " + emphasis;

		assertAccepted(Layout.STATEMENT, "{" + text + "}");
		assertAccepted(Layout.PHOTO_TEXT, "{\"image\": " + IMAGE + ", " + text + "}");
	}

	@Test
	void 사진과_글의_강조도_범위를_검사한다() {
		assertThat(rejected(Layout.PHOTO_TEXT, "{\"image\": " + IMAGE
				+ ", \"text\": \"매출\", \"emphasis\": {\"field\": \"image\", \"start\": 0, \"end\": 1}}").getViolations())
			.containsExactly(new Violation("emphasis.field", "UNKNOWN"));
	}

	@Test
	void 필수_글이_비면_강조는_따로_알리지_않는다() {
		String emphasis = "\"emphasis\": {\"field\": \"text\", \"start\": 0, \"end\": 1}";

		assertThat(rejected(Layout.STATEMENT, "{\"text\": \" \", " + emphasis + "}").getViolations())
			.containsExactly(new Violation("text", "REQUIRED"));
		assertThat(rejected(Layout.STATEMENT, "{" + emphasis + "}").getViolations())
			.containsExactly(new Violation("text", "REQUIRED"));
	}

	@Test
	void 강조가_배열이면_VALIDATION_FAILED다() {
		assertThat(rejected(Layout.STATEMENT, "{\"text\": \"매출\", \"emphasis\": [0, 1]}").getErrorCode())
			.isEqualTo(ErrorCode.VALIDATION_FAILED);
	}

	@Test
	void 강조는_저장할_JSON에_그대로_들어간다() {
		SlideContent content = SlideContents.parse(Layout.STATEMENT,
				JSON.readTree("{\"text\": \"매출 증가\", \"emphasis\": {\"field\": \"text\", \"start\": 0, \"end\": 2}}"));

		assertThat(SlideContents.toJson(content))
			.isEqualTo("{\"text\":\"매출 증가\",\"emphasis\":{\"field\":\"text\",\"start\":0,\"end\":2}}");
	}

	@Test
	void 강조를_고를_수_없는_레이아웃은_강조를_버린다() {
		SlideContent content = SlideContents.parse(Layout.BIG_NUMBER,
				JSON.readTree("{\"number\": \"42%\", \"emphasis\": {\"field\": \"number\", \"start\": 0, \"end\": 1}}"));

		assertThat(SlideContents.toJson(content)).isEqualTo("{\"number\":\"42%\"}");
	}

	@Test
	void content의_타입이_레이아웃과_맞지_않으면_VALIDATION_FAILED다() {
		assertThat(rejected(Layout.TEAM, "{\"members\": \"배열이 아님\"}").getErrorCode())
			.isEqualTo(ErrorCode.VALIDATION_FAILED);
		assertThat(rejected(Layout.STATEMENT, "\"객체가 아님\"").getErrorCode())
			.isEqualTo(ErrorCode.VALIDATION_FAILED);
	}

	private static ApiException rejected(Layout layout, String content) {
		ApiException rejected = catchThrowableOfType(ApiException.class,
				() -> SlideContents.parse(layout, JSON.readTree(content)));
		assertThat(rejected).as("%s %s 는 거부되어야 한다", layout, content).isNotNull();
		return rejected;
	}

	private static void assertAccepted(Layout layout, String content) {
		assertThatCode(() -> SlideContents.parse(layout, JSON.readTree(content))).doesNotThrowAnyException();
	}

	private static String team(int size) {
		List<String> members = IntStream.rangeClosed(1, size).mapToObj(i -> "{\"name\": \"구성원 " + i + "\"}").toList();
		return "{\"members\": [" + String.join(", ", members) + "]}";
	}

	private static String agenda(int size) {
		return "{\"items\": ["
				+ IntStream.rangeClosed(1, size).mapToObj(i -> "\"항목 " + i + "\"").collect(Collectors.joining(", "))
				+ "]}";
	}

}
