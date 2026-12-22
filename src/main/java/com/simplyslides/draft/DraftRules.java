package com.simplyslides.draft;

import java.util.List;

import com.simplyslides.slide.Layout;

/**
 * 메모 초안에만 있는 규칙(docs/spec.md "메모로 시작하기"). 숫자와 레이아웃 목록은 여기 한 곳에 있고,
 * 요청 검사(DraftController), LLM에 주는 지시와 출력 형식(DraftPrompt), 출력 검사(DraftOutput)가 모두 이 값을 쓴다.
 * 장 하나의 내용이 규칙에 맞는지는 여기서 정하지 않는다. 사람이 만든 슬라이드와 같은 검사(LayoutRules)를 그대로 쓴다.
 */
public final class DraftRules {

	/** 메모의 최대 글자 수(Java 문자열 길이). LLM에 보내는 입력의 크기, 곧 비용과 시간의 상한이다. */
	public static final int MAX_MEMO_CHARS = 3_000;

	/** 초안의 본문 장 수 상한. 3,000자 메모를 한 장에 한 가지씩 나누면 넉넉히 들어가는 수이고, 출력 토큰(비용과 시간)의 상한이기도 하다. */
	public static final int MAX_SLIDES = 20;

	/**
	 * 초안이 쓰는 레이아웃. 글자만으로 완성되는 세 가지다.
	 * 사진이 필수인 레이아웃(FULL_PHOTO, PHOTO_TEXT)은 사진 없이 검증을 통과하지 못하고, 구성원(TEAM)은 메모에서 만들 것이 아니며,
	 * 표지는 서비스가 붙인다.
	 */
	public static final List<Layout> LAYOUTS = List.of(Layout.STATEMENT, Layout.BIG_NUMBER, Layout.AGENDA);

	private DraftRules() {
	}

}
