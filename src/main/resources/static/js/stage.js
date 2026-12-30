// 편집 화면의 위 툴바와 가운데: 슬라이드 한 장, 그 아래 줄(지금 장의 글에 하는 일), 고정 버튼 바로 위의 쪽 표시(순서와 진행 막대).
// 버튼은 쓰는 빈도로 나눈다(docs/spec.md "화면"). 슬라이드 위쪽에는 아무것도 두지 않는다.
// 처음 그리기(topbar, stageView)와 넘길 때 바꾸기(showStagePage)가 같은 값(page)을 쓴다. 그래서 넘겨서 온 장과 새로 그린 장이 같은 모습이다.

import { h, toDom } from './dom.js';
import { layoutChangeTargets, layoutName } from './slide-content.js';
import { POLISH_TEXT, canPolish } from './slide-polish.js';
import { slideImages, slideTree } from './slide-render.js';
import { replaceSlide } from './slide-turn.js';
import { button, icon } from './ui.js';

const pageCount = ({ slides, index }) => `${index + 1} / ${slides.length}`;
const layoutHint = (layout) => `레이아웃 바꾸기, 지금은 ${layoutName(layout)}`;

/** 이 레이아웃의 장을 다른 레이아웃으로 바꿀 수 있는가(강조 4종). */
export function layoutChangeable(layout) {
	return layoutChangeTargets(layout).length > 0;
}

/**
 * 위 툴바(트리): 홈, 제목, 레이아웃, 내보내기. 가끔 쓰는 것을 둔다.
 *
 * @param state { title, layout, changeable } layout은 지금 장의 레이아웃. changeable이 false면 레이아웃 버튼은 자리만 지킨다
 * @param actions { rename, changeLayout, openExport }
 */
export function topbar({ title, layout, changeable }, { rename, changeLayout, openExport }) {
	return h('header', { class: 'topbar' }, [
		h('a', { class: 'button button--stacked', href: '/' }, [icon('home'), h('span', { class: 'button__label' }, ['홈'])]),
		button({ icon: 'edit', label: title, class: 'topbar__title', title: '덱 제목 고치기', onclick: rename }),
		button({
			icon: 'layout', label: '레이아웃', class: 'button--stacked', 'aria-label': layoutHint(layout), disabled: !changeable, 'data-key': 'layout', onclick: changeLayout,
		}),
		button({ icon: 'export', label: '내보내기', class: 'button--stacked', onclick: openExport }),
	]);
}

// 양옆 장의 사진. 보이지 않는 곳에 먼저 넣어 두면 넘겼을 때 이미 받아 둔 파일을 쓴다(재생 화면과 같은 방법).
function neighborImages({ slides, index }, drawing) {
	return [slides[index + 1], slides[index - 1]].filter(Boolean).flatMap((slide) => slideImages(slide, drawing));
}

/**
 * 편집 화면의 가운데(트리).
 *
 * @param state { slides, index }
 * @param drawing 그리기 모듈에 넘길 값({ images, theme })
 * @param actions { polish }
 */
export function stageView(state, drawing, actions) {
	const slide = state.slides[state.index];
	return h('main', { class: 'stage' }, [
		h('div', { class: 'stage__slide' }, [slideTree(slide, { ...drawing, editable: true })]),
		h('div', { class: 'stage__caption' }, [
			button({ icon: 'polish', label: POLISH_TEXT.open, hidden: !canPolish(slide), 'data-key': 'polish', onclick: actions.polish }),
		]),
		h('div', { class: 'stage__pager' }, [
			h('span', { class: 'stage__count' }, [pageCount(state)]),
			// 옆의 글자와 같은 내용이라 읽기 프로그램에는 숨긴다.
			h('progress', { class: 'stage__progress', max: String(state.slides.length), value: state.index + 1, 'aria-hidden': 'true' }),
		]),
		h('div', { class: 'stage__preload', hidden: true, 'aria-hidden': 'true' }, neighborImages(state, drawing)),
	]);
}

/** 넘긴 장을 보여 준다. 슬라이드와 그 장에 딸린 표시만 바꾸고, 버튼은 같은 요소로 남긴다. state.index는 넘긴 뒤의 순서다. */
export function showStagePage(root, state, slide, direction, drawing = {}) {
	replaceSlide(root.querySelector('.stage__slide'), slide, direction);
	root.querySelector('.stage__count').textContent = pageCount(state);
	root.querySelector('.stage__progress').value = state.index + 1;
	showStageTools(root, state.slides[state.index]);
	root.querySelector('.stage__preload').replaceChildren(...neighborImages(state, drawing).map((image) => toDom(image)));
}

/** 지금 장에 딸린 버튼(레이아웃, 글 다듬기)만 이 장에 맞춘다. 장을 넘겼을 때와 글을 고쳤을 때 부른다. slide는 덱의 슬라이드 값이다. */
export function showStageTools(root, slide) {
	const layoutButton = root.querySelector('[data-key="layout"]');
	layoutButton.setAttribute('aria-label', layoutHint(slide.layout));
	layoutButton.disabled = !layoutChangeable(slide.layout);
	root.querySelector('[data-key="polish"]').hidden = !canPolish(slide);
}
