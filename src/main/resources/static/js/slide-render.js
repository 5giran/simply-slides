// 슬라이드 그리기 모듈: 슬라이드 데이터 → 화면(트리).
// 편집, 전체보기, 재생, 공유 보기가 모두 이 함수 하나로 슬라이드를 그린다(PDF 인쇄 화면도 이 함수를 쓴다).
// 가져온 사진의 출처 표기도 여기서 그린다. 그래서 어느 화면에서든 같은 자리에 같은 글자가 나온다.
// 순수 함수다. DOM, 네트워크, 시계를 건드리지 않고 입력도 바꾸지 않는다. 그래서 Node에서 DOM 없이 테스트한다.
// 크기는 CSS(slide.css)가 슬라이드 폭에 비례해 정한다. 여기서는 구조와 class만 정한다.

import { h } from './dom.js';
import { emphasisOf } from './emphasis.js';
import { SLOT_RATIOS, imageBox, imageRatio, imageSources, pixabayLink, safeColor } from './image-fit.js';
import { usedImageIds } from './slide-content.js';

// 강조 글자의 크기 단계를 나누는 글자 수. 글자 수 상한이 없어서, 길면 한 단계씩 작게 그린다.
// 화면에서 재지 않고 글자 수로만 정한다. 같은 내용은 어느 화면에서든(PDF도) 같은 크기가 된다.
const TEXT_FIT_STEPS = [20, 60, 140];
// 큰 숫자는 훨씬 크게 그리므로 단계를 더 촘촘히 나눈다.
const NUMBER_FIT_STEPS = [4, 8, 16];
// 사용자가 나눈 줄 수로도 나눈다. 짧은 줄을 여러 개 쓰면 글자 수는 적어도 슬라이드 높이를 넘기 때문이다.
const LINE_FIT_STEPS = [3, 5, 8];

// 편집 모드에서 비어 있는 선택 칸에 보여 줄 자리 안내.
const PLACEHOLDERS = {
	subtitle: '부제 · 발표자 · 날짜',
	contact: '연락처',
	role: '역할',
	caption: '캡션',
	description: '설명',
};

// 편집 모드에서 사진이 보이지 않는 이미지 칸에 적는 안내.
const IMAGE_HINTS = {
	empty: '사진 넣기',
	pending: '사진을 처리하고 있어요',
	missing: '사진을 불러올 수 없어요',
};

// 이미지 칸의 종류(image-fit.js SLOT_RATIOS의 키) → slide.css에서 그 칸의 자리와 크기를 정하는 class.
const IMAGE_SLOT_CLASSES = {
	cover: 'cover__image',
	member: 'member__photo',
	'full-photo': 'full-photo__image',
	'photo-text': 'photo-text__image',
};

/**
 * 슬라이드 한 장을 그린다.
 *
 * @param slide { layout, content } (API 응답의 슬라이드 그대로)
 * @param options.editable true면 편집 화면용: 글자 칸에 data-field, 이미지 칸에 data-image가 붙고, 빈 선택 칸과 추가 버튼이 보인다
 * @param options.images 이 덱의 이미지(ID → API 응답의 이미지 하나, image-fit.js imageMap). 없으면 이미지 칸은 빈 칸이다
 * @param options.slideVw 슬라이드가 화면 폭의 몇 %로 그려지는가. 브라우저가 받을 이미지 크기를 고르는 기준이 된다
 * @param options.lazy true면 이미지를 화면에 가까워질 때 받는다(썸네일, 스크롤 보기의 먼 장)
 * @param options.links true면 출처 표기의 작가 이름과 Pixabay가 누를 수 있는 링크다(공유 보기, PDF).
 *   편집 화면은 슬라이드를 누르면 편집이 열리고 재생은 화면을 눌러 넘기므로 글자만 그린다
 * @param options.theme 덱의 테마 이름(LIGHT, DARK). 틀의 data-theme에 적기만 하고, 색은 slide.css가 입힌다.
 *   없으면 표시도 없다(기본 테마로 보인다)
 */
export function slideTree(slide, { editable = false, images = null, slideVw = 100, lazy = false, links = false, theme = null } = {}) {
	const content = slide.content ?? {};
	const draw = LAYOUTS[slide.layout];
	const body = draw ? draw(content, { editable, images, slideVw, lazy }) : h('div', { class: 'slide__body' });
	return h('div', { class: 'slide', 'data-layout': slide.layout, 'data-theme': theme ?? null }, [body, draw && imageCredit(content, images, links)]);
}

/**
 * 이 슬라이드가 그릴 <img>들(트리). 재생 화면이 다음 장의 이미지를 미리 받을 때 쓴다.
 * slideTree가 만드는 것과 같은 주소·sizes라서, 미리 받은 파일이 그 장을 그릴 때 그대로 쓰인다.
 */
export function slideImages(slide, options) {
	const found = [];
	const visit = (node) => {
		if (typeof node === 'string') {
			return;
		}
		if (node.tag === 'img') {
			found.push(node);
		}
		node.children.forEach(visit);
	};
	visit(slideTree(slide, { ...options, editable: false, lazy: false }));
	return found;
}

// 칸 전체를 칠하는 형광펜. 만든 사람이 고르지 않는 칸(표지의 제목, 큰 숫자)이 쓴다.
const WHOLE = { whole: true };

// docs/spec.md 레이아웃 표와 같은 순서.
const LAYOUTS = {
	FRONT_COVER: (c, ctx) => body('cover', [
		backgroundImage(c.image, ctx),
		textSlot('title', c.title, { class: 'cover__title', fit: true, mark: WHOLE, multiline: true, editable: ctx.editable }),
		textSlot('subtitle', c.subtitle, { class: 'cover__sub', placeholder: PLACEHOLDERS.subtitle, multiline: true, editable: ctx.editable }),
	]),

	BACK_COVER: (c, ctx) => body('cover', [
		backgroundImage(c.image, ctx),
		textSlot('message', c.message, { class: 'cover__title', fit: true, mark: WHOLE, multiline: true, editable: ctx.editable }),
		textSlot('contact', c.contact, { class: 'cover__sub', placeholder: PLACEHOLDERS.contact, multiline: true, editable: ctx.editable }),
	]),

	TEAM: (c, ctx) => {
		const members = c.members ?? [];
		return body('team-page', [
			h('div', { class: 'team', 'data-count': String(members.length) }, [
				...members.map((member, i) => h('div', { class: 'member' }, [
					imageSlot('member', `members.${i}.image`, member?.image, ctx),
					textSlot(`members.${i}.name`, member?.name, { class: 'member__name', editable: ctx.editable }),
					textSlot(`members.${i}.role`, member?.role, { class: 'member__role', placeholder: PLACEHOLDERS.role, editable: ctx.editable }),
				])),
			]),
			// 6명이 차도 버튼은 남긴다. 7명째를 누르면 화면이 "다음 장에 이어 만들까요?"를 묻는다.
			ctx.editable && addButton('add-member', '구성원 추가'),
		]);
	},

	AGENDA: (c, ctx) => {
		const items = c.items ?? [];
		return body('agenda-page', [
			h('ol', { class: 'agenda', 'data-count': String(items.length) }, items.map((item, i) => (
				h('li', { class: 'agenda__item' }, [textSlot(`items.${i}`, item, { class: 'agenda__text', editable: ctx.editable })])
			))),
			ctx.editable && items.length < 7 && addButton('add-item', '항목 추가'),
		]);
	},

	STATEMENT: (c, ctx) => body('statement', [
		textSlot('text', c.text, { class: 'statement__text', fit: true, mark: emphasisOf('STATEMENT', c), pickable: true, multiline: true, editable: ctx.editable }),
	]),

	FULL_PHOTO: (c, ctx) => body('full-photo', [
		imageSlot('full-photo', 'image', c.image, ctx),
		textSlot('caption', c.caption, { class: 'full-photo__caption', placeholder: PLACEHOLDERS.caption, multiline: true, editable: ctx.editable }),
	]),

	PHOTO_TEXT: (c, ctx) => body('photo-text', [
		imageSlot('photo-text', 'image', c.image, ctx),
		h('div', { class: 'photo-text__body' }, [
			textSlot('text', c.text, { class: 'photo-text__text', fit: true, mark: emphasisOf('PHOTO_TEXT', c), pickable: true, multiline: true, editable: ctx.editable }),
		]),
	]),

	BIG_NUMBER: (c, ctx) => body('big-number', [
		textSlot('number', c.number, { class: 'big-number__number', fit: true, mark: WHOLE, fitSteps: NUMBER_FIT_STEPS, editable: ctx.editable }),
		textSlot('description', c.description, { class: 'big-number__desc', placeholder: PLACEHOLDERS.description, multiline: true, editable: ctx.editable }),
	]),
};

function body(name, children) {
	return h('div', { class: `slide__body ${name}` }, children);
}

/**
 * 글자 칸 하나.
 * - 글자는 문자열 자식으로만 넣는다(toDom이 텍스트 노드로 만든다).
 * - fit: 크게 그리는 칸. 글자 수와 줄 수에 따라 크기 단계(fit-N)를 붙인다. 강조한 곳과는 상관없다.
 * - mark: 형광펜을 칠할 범위(emphasis.js emphasisOf). 없으면 칠하지 않는다.
 * - pickable: 만든 사람이 강조를 고를 수 있는 칸. 편집 모드에서 data-emphasis에 칸 이름을 적는다(emphasis-picker.js가 찾는다).
 * - multiline: 편집할 때 Enter가 줄바꿈인 칸. 아니면 Enter가 편집을 끝낸다.
 * - 비어 있으면 보기 모드에서는 그리지 않고, 편집 모드에서는 자리 안내를 그린다.
 */
function textSlot(field, value, options) {
	const { class: className, fit = false, mark = null, pickable = false, fitSteps = TEXT_FIT_STEPS, multiline = false, placeholder = '', editable } = options;
	const text = typeof value === 'string' ? value : '';
	const empty = text.trim() === '';
	if (empty && !editable) {
		return null;
	}
	const classes = [className];
	if (fit) {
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
	if (editable && pickable) {
		attrs['data-emphasis'] = field;
	}
	return h('p', attrs, markedText(text, mark));
}

/**
 * 글자 칸의 자식들: 범위 안의 글자만 형광펜(mark)으로 감싼다. 강조를 고르는 화면도 이 함수로 다시 칠한다.
 *
 * @param range { start, end, whole }(emphasis.js emphasisOf). null이면 칠하지 않는다
 */
export function markedText(text, range) {
	if (range === null) {
		return [text];
	}
	if (range.whole) {
		return [h('span', { class: 'mark' }, [text])];
	}
	return [
		text.slice(0, range.start),
		h('span', { class: 'mark mark--part' }, [text.slice(range.start, range.end)]),
		text.slice(range.end),
	].filter((part) => part !== '');
}

/** 크기 단계(1이 가장 크다). 글자 수로 정한 단계와 줄 수로 정한 단계 가운데 작게 그리는 쪽이다. */
function fitStep(text, steps) {
	return Math.max(stepOf([...text].length, steps), stepOf(text.split('\n').length, LINE_FIT_STEPS));
}

function stepOf(count, steps) {
	const step = steps.findIndex((limit) => count <= limit);
	return step === -1 ? steps.length + 1 : step + 1;
}

/**
 * 이미지 칸 하나.
 * - 칸의 자리와 크기는 CSS(slide.css)가 레이아웃마다 정해 둔다. 이미지가 오기 전에도, 오지 않아도 자리는 그대로다.
 * - 그릴 수 있는 이미지(READY)면 <img>를 넣는다. 처리 중이거나 실패했거나 목록에 없으면 빈 칸이다.
 * - 편집 모드에서는 칸을 눌러 이미지 패널을 연다(data-image = 내용에서 이 칸의 경로. 예: image, members.0.image).
 *
 * @param kind 칸의 종류(IMAGE_SLOT_CLASSES의 키)
 * @param field 슬라이드 내용에서 이 칸의 경로
 * @param slot 내용의 이미지 칸({ imageId, fit?, crop? }). 비어 있으면 undefined
 */
function imageSlot(kind, field, slot, ctx) {
	const image = slot?.imageId === undefined || slot?.imageId === null ? null : ctx.images?.get(slot.imageId);
	const sources = image ? imageSources(image, kind, ctx.slideVw) : null;
	const state = sources ? 'filled' : imageSlotState(slot, image);
	const attrs = { class: `image-slot ${IMAGE_SLOT_CLASSES[kind]} image-slot--${state}` };
	if (ctx.editable) {
		attrs['data-image'] = field;
		attrs.role = 'button';
		attrs.tabindex = '0';
		attrs['aria-label'] = sources ? '사진 바꾸기' : IMAGE_HINTS[state];
	}
	if (sources) {
		return h('div', attrs, [imageElement(kind, slot, image, sources, ctx.lazy)]);
	}
	return h('div', attrs, [ctx.editable && h('span', { class: 'image-slot__hint' }, [IMAGE_HINTS[state]])]);
}

// 사진이 보이지 않는 칸의 사정: 비어 있음 / 아직 처리 중 / 쓸 수 없음(실패했거나 목록에 없음).
function imageSlotState(slot, image) {
	if (slot?.imageId === undefined || slot?.imageId === null) {
		return 'empty';
	}
	return image?.status === 'UPLOADING' || image?.status === 'PROCESSING' ? 'pending' : 'missing';
}

/**
 * <img> 하나. 서버가 준 값은 image-fit.js의 검사를 통과한 것만 여기까지 온다.
 * - width·height: 파일이 오기 전에 브라우저가 비율을 알게 한다
 * - 대표 색(--image-color): 파일이 오기 전에 이미지 자리에 깔린다
 * - 자리(--image-x·y·width·height): 표시 방식과 보일 영역을 칸 안의 상자로 바꾼 값(image-fit.js imageBox)
 * 구성원 사진은 채우기 고정이다(docs/spec.md "이미지 칸").
 */
function imageElement(kind, slot, image, sources, lazy) {
	const box = imageBox(kind === 'member' ? { ...slot, fit: 'COVER' } : slot, imageRatio(image), SLOT_RATIOS[kind]);
	const cssVars = { '--image-x': box.x, '--image-y': box.y, '--image-width': box.width, '--image-height': box.height };
	const color = safeColor(image.dominantColor);
	if (color) {
		cssVars['--image-color'] = color;
	}
	return h('img', {
		class: 'image-slot__img',
		alt: '',
		// sizes와 srcset을 src보다 먼저 적는다. 속성이 붙는 순서대로 브라우저가 읽어도 src를 먼저 받는 일이 없다.
		sizes: sources.sizes,
		srcset: sources.srcset,
		src: sources.src,
		width: sources.width,
		height: sources.height,
		loading: lazy ? 'lazy' : null,
		decoding: 'async',
		draggable: 'false',
		onload: markLoaded,
		cssVars,
	});
}

/**
 * 출처 표기: 이 장이 그리는 사진 가운데 Pixabay에서 가져온 것마다 "Image by {작가} from Pixabay" 한 토막(docs/spec.md "출처 표기").
 * - 자리는 레이아웃과 상관없이 슬라이드의 왼쪽 아래 구석이다(slide.css). 편집·썸네일·재생·공유·PDF가 이 함수 하나로 그리므로 어디서나 같은 자리다.
 * - 올린 사진(출처가 Pixabay가 아님)과 아직 그릴 수 없는 사진(처리 중, 실패)에는 그리지 않는다.
 * - 작가 이름은 Pixabay가 준 글자다. 문자열 자식으로만 넣는다(toDom이 텍스트 노드로 만든다).
 * - links가 true일 때만 작가 이름 → 작가 페이지, Pixabay → 사진 페이지 링크다. 주소가 검사를 통과하지 못하면 글자만 남는다.
 *   새 창으로 열고, 열린 쪽이 이 창을 건드리거나 어디서 왔는지 알지 못하게 한다(noopener noreferrer).
 */
function imageCredit(content, images, links) {
	const photos = [...new Set(usedImageIds(content))]
		.map((imageId) => images?.get(imageId))
		.filter((image) => image?.source === 'PIXABAY' && image.status === 'READY');
	if (photos.length === 0) {
		return null;
	}
	const link = (text, address) => (links && pixabayLink(address) !== null
		? h('a', { class: 'slide__credit-link', href: address, target: '_blank', rel: 'noopener noreferrer' }, [text])
		: text);
	// 약관이 정한 영어 표기 그대로 적는다. 읽기 프로그램이 영어로 읽게 한다.
	return h('div', { class: 'slide__credit', lang: 'en' }, photos.map((image) => {
		const author = typeof image.authorName === 'string' ? image.authorName.trim() : '';
		return h('span', { class: 'slide__credit-item' }, [
			...(author === '' ? ['Image from '] : ['Image by ', link(author, image.authorUrl), ' from ']),
			link('Pixabay', image.sourceUrl),
		]);
	}));
}

/** <img>의 onload에 건다. 파일이 다 오면 깔아 둔 대표 색을 걷는다. 투명한 곳이 있는 PNG 뒤로 색이 비치지 않게 한다. */
export function markLoaded(event) {
	event.currentTarget.classList.add('is-loaded');
}

/** 표지의 배경 사진(선택 칸). 사진이 있을 때만 자리를 그린다. */
function backgroundImage(slot, ctx) {
	return slot ? imageSlot('cover', 'image', slot, ctx) : null;
}

function addButton(action, label) {
	return h('button', { class: 'slide-add', type: 'button', 'data-action': action }, [`+ ${label}`]);
}
