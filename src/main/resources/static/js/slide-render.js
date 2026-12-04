// 슬라이드 그리기 모듈: 슬라이드 데이터 → 화면(트리).
// 편집, 전체보기, 재생, 공유 보기가 모두 이 함수 하나로 슬라이드를 그린다(PDF 인쇄 화면도 이 함수를 쓴다).
// 순수 함수다. DOM, 네트워크, 시계를 건드리지 않고 입력도 바꾸지 않는다. 그래서 Node에서 DOM 없이 테스트한다.
// 크기는 CSS(slide.css)가 슬라이드 폭에 비례해 정한다. 여기서는 구조와 class만 정한다.

import { h } from './dom.js';

// 강조 글자의 크기 단계를 나누는 글자 수. 글자 수 상한이 없어서, 길면 한 단계씩 작게 그린다.
// 화면에서 재지 않고 글자 수로만 정한다. 같은 내용은 어느 화면에서든(PDF도) 같은 크기가 된다.
const TEXT_FIT_STEPS = [20, 60, 140];
// 큰 숫자는 훨씬 크게 그리므로 단계를 더 촘촘히 나눈다.
const NUMBER_FIT_STEPS = [4, 8, 16];

// 편집 모드에서 비어 있는 선택 칸에 보여 줄 자리 안내.
const PLACEHOLDERS = {
	subtitle: '부제 · 발표자 · 날짜',
	contact: '연락처',
	role: '역할',
	caption: '캡션',
	description: '설명 한 줄',
};

/**
 * 슬라이드 한 장을 그린다.
 *
 * @param slide { layout, content } (API 응답의 슬라이드 그대로)
 * @param options.editable true면 편집 화면용: 글자 칸에 data-field가 붙고, 빈 선택 칸과 추가 버튼이 보인다
 */
export function slideTree(slide, { editable = false } = {}) {
	const content = slide.content ?? {};
	const draw = LAYOUTS[slide.layout];
	const body = draw ? draw(content, editable) : h('div', { class: 'slide__body' });
	return h('div', { class: 'slide', 'data-layout': slide.layout }, [body]);
}

// docs/spec.md 레이아웃 표와 같은 순서.
const LAYOUTS = {
	FRONT_COVER: (c, editable) => body('cover', [
		backgroundImage(c.image),
		textSlot('title', c.title, { class: 'cover__title', emphasis: true, multiline: true, editable }),
		textSlot('subtitle', c.subtitle, { class: 'cover__sub', placeholder: PLACEHOLDERS.subtitle, editable }),
	]),

	BACK_COVER: (c, editable) => body('cover', [
		backgroundImage(c.image),
		textSlot('message', c.message, { class: 'cover__title', emphasis: true, multiline: true, editable }),
		textSlot('contact', c.contact, { class: 'cover__sub', placeholder: PLACEHOLDERS.contact, editable }),
	]),

	TEAM: (c, editable) => {
		const members = c.members ?? [];
		return body('team-page', [
			h('div', { class: 'team', 'data-count': String(members.length) }, [
				...members.map((member, i) => h('div', { class: 'member' }, [
					imageSlot('member__photo'),
					textSlot(`members.${i}.name`, member?.name, { class: 'member__name', editable }),
					textSlot(`members.${i}.role`, member?.role, { class: 'member__role', placeholder: PLACEHOLDERS.role, editable }),
				])),
			]),
			// 6명이 차도 버튼은 남긴다. 7명째를 누르면 화면이 "다음 장에 이어 만들까요?"를 묻는다.
			editable && addButton('add-member', '구성원 추가'),
		]);
	},

	AGENDA: (c, editable) => {
		const items = c.items ?? [];
		return body('agenda-page', [
			h('ol', { class: 'agenda', 'data-count': String(items.length) }, items.map((item, i) => (
				h('li', { class: 'agenda__item' }, [textSlot(`items.${i}`, item, { class: 'agenda__text', editable })])
			))),
			editable && items.length < 7 && addButton('add-item', '항목 추가'),
		]);
	},

	STATEMENT: (c, editable) => body('statement', [
		textSlot('text', c.text, { class: 'statement__text', emphasis: true, multiline: true, editable }),
	]),

	FULL_PHOTO: (c, editable) => body('full-photo', [
		imageSlot('full-photo__image'),
		textSlot('caption', c.caption, { class: 'full-photo__caption', placeholder: PLACEHOLDERS.caption, editable }),
	]),

	PHOTO_TEXT: (c, editable) => body('photo-text', [
		imageSlot('photo-text__image'),
		h('div', { class: 'photo-text__body' }, [
			textSlot('text', c.text, { class: 'photo-text__text', emphasis: true, multiline: true, editable }),
		]),
	]),

	BIG_NUMBER: (c, editable) => body('big-number', [
		textSlot('number', c.number, { class: 'big-number__number', emphasis: true, fitSteps: NUMBER_FIT_STEPS, editable }),
		textSlot('description', c.description, { class: 'big-number__desc', placeholder: PLACEHOLDERS.description, editable }),
	]),
};

function body(name, children) {
	return h('div', { class: `slide__body ${name}` }, children);
}

/**
 * 글자 칸 하나.
 * - 글자는 문자열 자식으로만 넣는다(toDom이 텍스트 노드로 만든다).
 * - emphasis: 이 레이아웃의 강조 칸. 형광펜(mark)을 씌우고 글자 수에 따라 크기 단계(fit-N)를 붙인다.
 * - 비어 있으면 보기 모드에서는 그리지 않고, 편집 모드에서는 자리 안내를 그린다.
 */
function textSlot(field, value, options) {
	const { class: className, emphasis = false, fitSteps = TEXT_FIT_STEPS, multiline = false, placeholder = '', editable } = options;
	const text = typeof value === 'string' ? value : '';
	const empty = text.trim() === '';
	if (empty && !editable) {
		return null;
	}
	const classes = [className];
	if (emphasis) {
		classes.push(`fit-${fitStep(text, fitSteps)}`);
	}
	if (empty) {
		classes.push('is-empty');
	}
	const attrs = { class: classes.join(' ') };
	if (editable) {
		attrs['data-field'] = field;
		attrs['data-multiline'] = multiline;
		attrs.tabindex = '0'; // 키보드로도 칸에 갈 수 있게
	}
	if (empty) {
		return h('p', attrs, [placeholder]);
	}
	return h('p', attrs, [emphasis ? h('span', { class: 'mark' }, [text]) : text]);
}

/** 글자 수 → 크기 단계(1이 가장 크다). */
function fitStep(text, steps) {
	const length = [...text].length;
	const step = steps.findIndex((limit) => length <= limit);
	return step === -1 ? steps.length + 1 : step + 1;
}

/** 이미지 칸. 이미지 기능이 붙기 전까지는 빈 칸으로 그린다. */
function imageSlot(className) {
	return h('div', { class: `image-slot ${className}` });
}

/** 표지의 배경 사진(선택 칸). 사진이 있을 때만 자리를 그린다. */
function backgroundImage(image) {
	return image ? imageSlot('cover__image') : null;
}

function addButton(action, label) {
	return h('button', { class: 'slide-add', type: 'button', 'data-action': action }, [`+ ${label}`]);
}
