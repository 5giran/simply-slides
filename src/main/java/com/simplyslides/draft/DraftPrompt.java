package com.simplyslides.draft;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import com.simplyslides.deck.DeckService;
import com.simplyslides.slide.LayoutRules;

/**
 * LLM에 보내는 글. 글 자체는 코드가 아니라 src/main/resources/prompts/ 아래 파일 세 개에 있다.
 * - memo-draft.md: 지시(무엇을 하고 무엇을 하지 않는가, 레이아웃, 출력)
 * - memo-draft-schema.json: 출력 형식(JSON 스키마). LLM은 이 모양으로만 답한다(구조화 출력)
 * - memo-draft-retry.md: 출력이 규칙을 어겼을 때 다시 요청하는 글
 * 파일 안의 {이름}은 앱이 뜰 때 상수로 바꾼다. 숫자와 레이아웃 목록을 파일에 다시 적지 않으려는 것이다.
 * 레이아웃별 필수 칸은 지시에 글로 적혀 있다. 검사기(LayoutRules)와 어긋나면 DraftPromptTests가 깨진다.
 */
@Component
class DraftPrompt {

	private final String instructions;

	private final String outputSchema;

	private final String retryTemplate;

	DraftPrompt() {
		this.instructions = fill(read("prompts/memo-draft.md"));
		this.outputSchema = fill(read("prompts/memo-draft-schema.json"));
		this.retryTemplate = read("prompts/memo-draft-retry.md");
	}

	/** 지시. 요청마다 같다. 메모는 여기에 섞지 않고 따로(user 메시지로) 보낸다. */
	String instructions() {
		return instructions;
	}

	String outputSchema() {
		return outputSchema;
	}

	/** 다시 요청하는 글. 더하는 것은 어긴 곳과 이유뿐이다(예: "slides[1].content.text: REQUIRED"). */
	String retry(List<String> violations) {
		return retryTemplate.replace("{violations}",
				violations.stream().map(violation -> "- " + violation).collect(Collectors.joining("\n")));
	}

	private static String fill(String template) {
		return template.replace("{maxSlides}", Integer.toString(DraftRules.MAX_SLIDES))
			.replace("{maxAgendaItems}", Integer.toString(LayoutRules.MAX_AGENDA_ITEMS))
			.replace("{maxTitleChars}", Integer.toString(DeckService.MAX_TITLE_CHARS))
			.replace("{layouts}",
					DraftRules.LAYOUTS.stream().map(layout -> '"' + layout.name() + '"').collect(Collectors.joining(", ")));
	}

	private static String read(String path) {
		try {
			return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			// 파일이 없으면 앱이 뜨지 않는다. 요청을 받고 나서야 알게 되는 것보다 낫다.
			throw new UncheckedIOException(e);
		}
	}

}
