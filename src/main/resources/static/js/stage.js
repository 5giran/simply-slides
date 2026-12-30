// 편집 화면의 위 툴바와 가운데: 슬라이드 한 장, 그 아래 줄(지금 장의 글에 하는 일), 고정 버튼 바로 위의 쪽 표시(순서와 진행 막대).
// 버튼은 쓰는 빈도로 나눈다(docs/spec.md "화면"). 슬라이드 위쪽에는 아무것도 두지 않는다.
// 위아래 막대와 슬라이드 아래 줄은 두 모양이다: 편집(data-mode="edit")과 강조 고르기(data-mode="pick"). 둘 다 만들어 두고 하나를 숨긴다.
// 처음 그리기(topbar, stageView)와 넘길 때 바꾸기(showStagePage)가 같은 값(page)을 쓴다. 그래서 넘겨서 온 장과 새로 그린 장이 같은 모습이다.

import { h, toDom } from './dom.js';
import { emphasizedText } from './emphasis.js';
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
	return h('header', { class: 'topbar', 'data-mode': 'edit' }, [
		h('a', { class: 'button button--stacked', href: '/' }, [icon('home'), h('span', { class: 'button__label' }, ['홈'])]),
		button({ icon: 'edit', label: title, class: 'topbar__title', title: '덱 제목 고치기', onclick: rename }),
		button({
			icon: 'layout', label: '레이아웃', class: 'button--stacked', 'aria-label': layoutHint(layout), disabled: !changeable, 'data-key': 'layout', onclick: changeLayout,
		}),
		button({ icon: 'export', label: '내보내기', class: 'button--stacked', onclick: openExport }),
	]);
}

/** 강조를 고르는 동안의 위 막대(트리). 편집의 막대와 높이가 같아서 바뀌어도 슬라이드가 움직이지 않는다. */
export function pickingTopbar() {
	return h('header', { class: 'topbar', 'data-mode': 'pick', hidden: true }, [h('h1', { class: 'topbar__heading' }, ['무엇을 강조할까요?'])]);
}

/** 강조를 고르는 동안의 아래 버튼(트리). actions는 { cancel, paintAll, done }. */
export function pickingBottombar({ cancel, paintAll, done }) {
	return h('nav', { class: 'bottombar', 'data-mode': 'pick', hidden: true }, [
		button({ icon: 'close', label: '취소', onclick: cancel }),
		button({ icon: 'mark', label: '전체 칠하기', onclick: paintAll }),
		button({ icon: 'check', label: '완료', kind: 'primary', onclick: done }),
	]);
}

/** 강조를 고르는 화면으로 들어가고(on) 나온다. 요소를 새로 만들지 않고 숨기고 보이기만 한다(emphasis-picker.js). */
export function showPicking(root, on) {
	root.classList.toggle('is-picking', on);
	for (const bar of root.querySelectorAll('[data-mode]')) {
		bar.hidden = (bar.dataset.mode === 'pick') !== on;
	}
}

const knob = (side, label) => h('div', { class: `knob knob--${side}`, role: 'slider', tabindex: '0', 'aria-label': label, 'data-knob': side, hidden: true });

// 양옆 장의 사진. 보이지 않는 곳에 먼저 넣어 두면 넘겼을 때 이미 받아 둔 파일을 쓴다(재생 화면과 같은 방법).
function neighborImages({ slides, index }, drawing) {
	return [slides[index + 1], slides[index - 1]].filter(Boolean).flatMap((slide) => slideImages(slide, drawing));
}

/**
 * 편집 화면의 가운데(트리).
 *
 * @param state { slides, index }
 * @param drawing 그리기 모듈에 넘길 값({ images, theme })
 * @param actions { pickEmphasis, polish }
 */
export function stageView(state, drawing, actions) {
	const slide = state.slides[state.index];
	const emphasized = emphasizedText(slide.layout, slide.content);
	return h('main', { class: 'stage' }, [
		// 손잡이와 돋보기는 슬라이드 밖으로 나와도 잘리지 않게 슬라이드 칸의 바깥에 둔다.
		h('div', { class: 'stage__board' }, [
			h('div', { class: 'stage__slide' }, [slideTree(slide, { ...drawing, editable: true })]),
			knob('start', '강조의 시작'),
			knob('end', '강조의 끝'),
			h('div', { class: 'loupe', hidden: true, inert: true, 'aria-hidden': 'true' }, [
				h('div', { class: 'loupe__view' }),
				h('div', { class: 'loupe__line' }),
			]),
		]),
		h('div', { class: 'stage__caption', 'data-mode': 'edit' }, [
			// 지금 강조한 글을 형광펜 모양으로 보여 준다.
			h('button', { type: 'button', class: 'button stage__emphasis', hidden: emphasized === '', 'data-key': 'emphasis', onclick: actions.pickEmphasis }, [
				icon('mark'),
				h('span', { class: 'button__label' }, ['강조']),
				h('span', { class: 'stage__emphasized' }, [emphasized]),
			]),
			button({ icon: 'polish', label: POLISH_TEXT.open, hidden: !canPolish(slide), 'data-key': 'polish', onclick: actions.polish }),
		]),
		// 강조를 고르는 동안의 빈 줄. 높이가 같아야 들어가고 나올 때 슬라이드가 움직이지 않는다.
		h('div', { class: 'stage__caption', 'data-mode': 'pick', hidden: true }),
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

/** 지금 장에 딸린 버튼(레이아웃, 강조, 글 다듬기)만 이 장에 맞춘다. 장을 넘겼을 때와 글을 고쳤을 때 부른다. slide는 덱의 슬라이드 값이다. */
export function showStageTools(root, slide) {
	const layoutButton = root.querySelector('[data-key="layout"]');
	layoutButton.setAttribute('aria-label', layoutHint(slide.layout));
	layoutButton.disabled = !layoutChangeable(slide.layout);
	const emphasized = emphasizedText(slide.layout, slide.content);
	root.querySelector('[data-key="emphasis"]').hidden = emphasized === '';
	root.querySelector('.stage__emphasized').textContent = emphasized;
	root.querySelector('[data-key="polish"]').hidden = !canPolish(slide);
}
