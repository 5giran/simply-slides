package com.simplyslides.polish;

import java.util.List;

import com.simplyslides.slide.Layout;

/**
 * 글 다듬기에만 있는 규칙(docs/spec.md "글 다듬기"). 숫자와 레이아웃 목록은 여기 한 곳에 있고,
 * 대상 검사(PolishTarget), LLM에 주는 지시와 출력 형식(PolishPrompt), 출력 검사(PolishOutput)가 모두 이 값을 쓴다.
 * 제안으로 만든 장이 규칙에 맞는지는 여기서 정하지 않는다. 사람이 만든 슬라이드와 같은 검사(LayoutRules)를 그대로 쓴다.
 */
public final class PolishRules {

	/** 다듬을 수 있는 글의 가장 짧은 길이(Java 문자열 길이). 이보다 짧은 글은 줄일 것이 없어서 LLM을 부르지 않는다. */
	public static final int MIN_TEXT_CHARS = 20;

	/** 다듬을 수 있는 글의 가장 긴 길이. LLM에 보내는 입력의 크기, 곧 비용과 시간의 상한이다. */
	public static final int MAX_TEXT_CHARS = 500;

	/** 제안의 글 수 상한. 1개면 줄인 것이고 2개면 두 장으로 나눈 것이다. 그보다 잘게 나누는 것은 덱을 다시 짜는 일이라 하지 않는다. */
	public static final int MAX_TEXTS = 2;

	/** 다듬는 대상: 글(text)이 강조인 레이아웃. 큰 숫자의 강조는 숫자이고, 목차·구성원·표지는 문장이 아니다. */
	public static final List<Layout> LAYOUTS = List.of(Layout.STATEMENT, Layout.PHOTO_TEXT);

	private PolishRules() {
	}

}
