// 편집 화면의 가운데: 슬라이드 한 장, 그 아래 줄(레이아웃 이름, 글 다듬기), 고정 버튼 바로 위의 쪽 표시(순서와 진행 막대).
// 처음 그리기(stageView)와 넘길 때 바꾸기(showStagePage)가 같은 값(page)을 쓴다. 그래서 넘겨서 온 장과 새로 그린 장이 같은 모습이다.

import { h, toDom } from './dom.js';
import { layoutChangeTargets, layoutName } from './slide-content.js';
import { POLISH_TEXT, canPolish } from './slide-polish.js';
import { slideImages, slideTree } from './slide-render.js';
import { replaceSlide } from './slide-turn.js';
import { button } from './ui.js';

// 지금 장에 딸린 표시. 레이아웃을 바꿀 수 있는 장(강조 4종)은 이름이 버튼이고, 나머지는 글자다.
// 넘겨도 버튼 요소가 남도록 두 모양을 모두 만들어 두고 하나를 숨긴다.
function page({ slides, index }) {
	const slide = slides[index];
	return {
		count: `${index + 1} / ${slides.length}`,
		name: layoutName(slide.layout),
		changeable: layoutChangeTargets(slide.layout).length > 0,
		polishable: canPolish(slide),
	};
}

const layoutHint = (name) => `${name}, 레이아웃 바꾸기`;

// 양옆 장의 사진. 보이지 않는 곳에 먼저 넣어 두면 넘겼을 때 이미 받아 둔 파일을 쓴다(재생 화면과 같은 방법).
function neighborImages({ slides, index }, drawing) {
	return [slides[index + 1], slides[index - 1]].filter(Boolean).flatMap((slide) => slideImages(slide, drawing));
}

/**
 * 편집 화면의 가운데(트리).
 *
 * @param state { slides, index }
 * @param drawing 그리기 모듈에 넘길 값({ images, theme })
 * @param actions { changeLayout, polish }
 */
export function stageView(state, drawing, actions) {
	const { count, name, changeable, polishable } = page(state);
	return h('main', { class: 'stage' }, [
		h('div', { class: 'stage__slide' }, [slideTree(state.slides[state.index], { ...drawing, editable: true })]),
		h('p', { class: 'stage__caption' }, [
			h('span', { class: 'stage__name', hidden: changeable }, [name]),
			button({
				icon: 'layout', label: name, title: '레이아웃 바꾸기', 'aria-label': layoutHint(name), hidden: !changeable, 'data-key': 'layout', onclick: actions.changeLayout,
			}),
			button({ icon: 'polish', label: POLISH_TEXT.open, hidden: !polishable, 'data-key': 'polish', onclick: actions.polish }),
		]),
		h('div', { class: 'stage__pager' }, [
			h('span', { class: 'stage__count' }, [count]),
			// 옆의 글자와 같은 내용이라 읽기 프로그램에는 숨긴다.
			h('progress', { class: 'stage__progress', max: String(state.slides.length), value: state.index + 1, 'aria-hidden': 'true' }),
		]),
		h('div', { class: 'stage__preload', hidden: true, 'aria-hidden': 'true' }, neighborImages(state, drawing)),
	]);
}

/** 넘긴 장을 보여 준다. 슬라이드와 그 장에 딸린 표시만 바꾸고, 버튼은 같은 요소로 남긴다. state.index는 넘긴 뒤의 순서다. */
export function showStagePage(root, state, slide, direction, drawing = {}) {
	const { count, name, changeable, polishable } = page(state);
	replaceSlide(root.querySelector('.stage__slide'), slide, direction);
	root.querySelector('.stage__count').textContent = count;
	root.querySelector('.stage__progress').value = state.index + 1;
	const nameText = root.querySelector('.stage__name');
	nameText.textContent = name;
	nameText.hidden = changeable;
	const layoutButton = root.querySelector('[data-key="layout"]');
	layoutButton.querySelector('.button__label').textContent = name;
	layoutButton.setAttribute('aria-label', layoutHint(name));
	layoutButton.hidden = !changeable;
	root.querySelector('[data-key="polish"]').hidden = !polishable;
	root.querySelector('.stage__preload').replaceChildren(...neighborImages(state, drawing).map((image) => toDom(image)));
}
