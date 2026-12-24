// 덱의 테마: 고를 수 있는 목록과 고르기 창(전체보기의 [테마]).
// 테마는 덱 하나에 하나이고 모든 장에 함께 적용된다(docs/spec.md "테마").
// - 어떤 테마가 있는지는 서버가 정한다(Theme enum). 목록에 없는 값은 서버가 400으로 거절한다.
// - 색 값은 css/slide.css 맨 위 한 곳에 있다. 그리기 모듈이 테마 이름을 슬라이드 틀에 적으면(data-theme) 그 파일이 색을 입힌다.
// - 여기에는 고르기 창에 보일 순서와 이름만 있다.
// 세 곳의 목록이 같은지는 src/test/js/deck-theme.test.js가 확인한다.

import { h } from './dom.js';
import { slideTree } from './slide-render.js';
import { closeDialog, openDialog } from './ui.js';

/** 새 덱의 테마. slide.css에서는 data-theme이 없는 `.slide` 블록이 이 테마다. */
export const DEFAULT_THEME = 'LIGHT';

/** 고르기 창에 보이는 순서. id는 서버의 테마 이름이자 slide.css의 data-theme 값이다. */
export const THEMES = [
	{ id: 'LIGHT', name: '흰 바탕' },
	{ id: 'DARK', name: '검은 바탕' },
];

/** 덱의 테마. 테마가 생기기 전에 받아 둔 응답에는 값이 없다. 그 덱은 기본 테마다. */
export function themeOf(deck) {
	return deck.theme ?? DEFAULT_THEME;
}

/**
 * 고르기 창의 본문(트리). 테마마다 미리보기와 이름이 있고, 지금 테마는 눌린 상태(aria-pressed)로 표시한다.
 * 창이 열릴 때의 포커스도 지금 테마에 둔다. 그러지 않으면 브라우저가 첫 버튼에 포커스 표시를 그려서, 표시가 두 군데에 보인다.
 * 미리보기는 이 덱의 앞표지 글자를 그 테마로 그린 것이다(다른 화면과 같은 그리기 모듈).
 * 사진은 넣지 않는다. 사진이 덮으면 바탕색이 보이지 않는다.
 *
 * @param deck { theme, slides }. 첫 장은 언제나 앞표지다
 * @param onPick (누른 이벤트, 테마 이름) => 테마를 눌렀을 때
 */
export function themePickerBody(deck, onPick) {
	const cover = deck.slides[0].content;
	const sample = { layout: 'FRONT_COVER', content: { title: cover.title, subtitle: cover.subtitle } };
	const current = themeOf(deck);
	return [
		h('p', { class: 'dialog__text' }, ['모든 장에 함께 적용돼요.']),
		h('div', { class: 'layout-grid' }, THEMES.map((theme) => h('button', {
			type: 'button',
			class: 'layout-choice theme-choice',
			'aria-pressed': String(theme.id === current),
			autofocus: theme.id === current,
			onclick: (event) => onPick(event, theme.id),
		}, [
			h('span', { class: 'layout-choice__preview', 'aria-hidden': 'true' }, [slideTree(sample, { theme: theme.id })]),
			h('span', { class: 'layout-choice__name' }, [theme.name]),
		]))),
	];
}

/**
 * 고르기 창이 닫히며 돌려준 값 → 바꿀 테마. 바꿀 것이 없으면 null이다:
 * 창을 그냥 닫았거나, 지금 테마를 다시 골랐거나, 목록에 없는 값이다. 이때는 서버에 보내지 않는다.
 */
export function pickedTheme(answer, deck) {
	const known = THEMES.some((theme) => theme.id === answer);
	return known && answer !== themeOf(deck) ? answer : null;
}

/** 고르기 창을 열고, 바꿀 테마(없으면 null)를 돌려준다. */
export async function openThemePicker(deck) {
	const answer = await openDialog({
		title: '어떤 테마로 바꿀까요?',
		sheet: true,
		body: themePickerBody(deck, closeDialog),
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	return pickedTheme(answer, deck);
}
