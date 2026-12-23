package com.simplyslides.draft;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.simplyslides.common.error.ApiException;
import com.simplyslides.common.error.Violation;
import com.simplyslides.slide.Layout;
import com.simplyslides.slide.LayoutRules;
import com.simplyslides.slide.SlideContents;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * LLM에 보내는 지시와 출력 형식이 서비스의 규칙과 어긋나지 않는지 본다. 스프링 컨텍스트 없이 파일만 읽는다.
 * 지시는 사람이 쓴 글이라 규칙(LayoutRules)이 바뀌어도 저절로 따라오지 않는다. 어긋나면 여기서 빌드가 깨진다.
 */
class DraftPromptTests {

	static final JsonMapper JSON = JsonMapper.builder().build();

	DraftPrompt prompt = new DraftPrompt();

	@Test
	void 지시에는_초안이_쓰는_레이아웃마다_한_줄이_있고_검사기가_요구하는_필수_칸이_필수로_적혀_있다() {
		for (Layout layout : DraftRules.LAYOUTS) {
			String line = prompt.instructions()
				.lines()
				.filter(candidate -> candidate.startsWith("- `" + layout.name() + "`"))
				.findFirst()
				.orElseThrow(() -> new AssertionError("지시에 " + layout + "의 줄이 없다"));

			// 빈 내용을 검사기에 넣으면 필수 칸이 어긴 칸으로 나온다.
			assertThat(requiredFields(layout)).isNotEmpty()
				.allSatisfy(field -> assertThat(line).contains("`" + field + "`(필수)"));
		}
		// 초안이 쓰지 않는 레이아웃은 지시에 나오지 않는다.
		for (Layout layout : Layout.values()) {
			if (!DraftRules.LAYOUTS.contains(layout)) {
				assertThat(prompt.instructions()).doesNotContain(layout.name());
			}
		}
	}

	@Test
	void 지시와_출력_형식의_숫자는_상수에서_온다() {
		assertThat(prompt.instructions()).doesNotContain("{")
			.contains("1~" + LayoutRules.MAX_AGENDA_ITEMS + "개")
			.contains("1~" + DraftRules.MAX_SLIDES + "장");

		JsonNode schema = JSON.readTree(prompt.outputSchema());
		JsonNode slides = schema.path("properties").path("slides");
		assertThat(slides.path("maxItems").intValue()).isEqualTo(DraftRules.MAX_SLIDES);
		JsonNode slide = slides.path("items").path("properties");
		assertThat(slide.path("layout").path("enum").valueStream().map(JsonNode::stringValue))
			.containsExactlyElementsOf(DraftRules.LAYOUTS.stream().map(Layout::name).toList());
		assertThat(slide.path("content").path("properties").path("items").path("maxItems").intValue())
			.isEqualTo(LayoutRules.MAX_AGENDA_ITEMS);
	}

	@Test
	void 다시_요청하는_글에는_어긴_곳과_이유가_한_줄씩_들어간다() {
		String retry = prompt.retry(List.of("slides[1].content.text: REQUIRED", "slides[2].layout: NOT_ALLOWED"));

		assertThat(retry).contains("- slides[1].content.text: REQUIRED\n- slides[2].layout: NOT_ALLOWED")
			.doesNotContain("{violations}");
	}

	private static List<String> requiredFields(Layout layout) {
		try {
			SlideContents.parse(layout, JSON.createObjectNode());
			return List.of();
		}
		catch (ApiException rule) {
			return rule.getViolations().stream().map(Violation::field).toList();
		}
	}

}
