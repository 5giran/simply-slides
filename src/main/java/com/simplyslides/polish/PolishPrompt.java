package com.simplyslides.polish;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * LLM에 보내는 글. 글 자체는 코드가 아니라 src/main/resources/prompts/ 아래 파일 세 개에 있다.
 * - slide-polish.md: 지시(무엇을 하고 무엇을 하지 않는가, 출력)
 * - slide-polish-schema.json: 출력 형식(JSON 스키마). LLM은 이 모양으로만 답한다(구조화 출력)
 * - slide-polish-retry.md: 출력이 검사를 어겼을 때 다시 요청하는 글
 * 파일 안의 {maxTexts}는 앱이 뜰 때 상수(PolishRules)로 바꾼다. 숫자를 파일에 다시 적지 않으려는 것이다.
 */
@Component
class PolishPrompt {

	private final String instructions;

	private final String outputSchema;

	private final String retryTemplate;

	PolishPrompt() {
		this.instructions = fill(read("prompts/slide-polish.md"));
		this.outputSchema = fill(read("prompts/slide-polish-schema.json"));
		this.retryTemplate = fill(read("prompts/slide-polish-retry.md"));
	}

	/** 지시. 요청마다 같다. 장의 글은 여기에 섞지 않고 따로(user 메시지로) 보낸다. */
	String instructions() {
		return instructions;
	}

	String outputSchema() {
		return outputSchema;
	}

	/** 다시 요청하는 글. 더하는 것은 어긴 곳과 이유뿐이다(예: "texts[0]: NOT_SHORTER"). */
	String retry(List<String> violations) {
		return retryTemplate.replace("{violations}",
				violations.stream().map(violation -> "- " + violation).collect(Collectors.joining("\n")));
	}

	private static String fill(String template) {
		return template.replace("{maxTexts}", Integer.toString(PolishRules.MAX_TEXTS));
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
