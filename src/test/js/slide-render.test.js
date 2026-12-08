import assert from 'node:assert/strict';
import { test } from 'node:test';

import { toDom } from '../../main/resources/static/js/dom.js';
import { slideImages, slideTree } from '../../main/resources/static/js/slide-render.js';
import { byClass, deepFreeze, elements, fakeDocument, texts } from './support.js';

// docs/spec.md 레이아웃 표와 같은 순서. 선택 칸까지 모두 채운 내용이다.
const FULL = {
	FRONT_COVER: { title: '3분기 성과', subtitle: '오기란 · 2026-12-03', image: { imageId: 1 } },
	BACK_COVER: { message: '감사합니다', contact: 'me@example.com', image: { imageId: 1 } },
	TEAM: { members: [{ name: '가', role: '기획', image: { imageId: 2 } }, { name: '나' }] },
	AGENDA: { items: ['배경', '문제', '해결'] },
	STATEMENT: { text: '한 장에 하나만 강조한다' },
	FULL_PHOTO: { image: { imageId: 3 }, caption: '현장 사진' },
	PHOTO_TEXT: { image: { imageId: 3 }, text: '사진은 글을 받친다' },
	BIG_NUMBER: { number: '87%', description: '재방문율' },
};

function slide(layout, content = FULL[layout]) {
	return { id: 1, position: 0, layout, content };
}

test('레이아웃 8종을 모두 그리고, 바깥은 16:9 슬라이드 틀 하나다', () => {
	for (const layout of Object.keys(FULL)) {
		const tree = slideTree(slide(layout));

		assert.equal(tree.attrs.class, 'slide', layout);
		assert.equal(tree.attrs['data-layout'], layout);
		assert.equal(tree.children.length, 1, layout);
	}
});

test('강조 표시(형광펜)는 레이아웃이 정한 칸 하나에만 있다', () => {
	const emphasized = {
		FRONT_COVER: '3분기 성과',
		BACK_COVER: '감사합니다',
		STATEMENT: '한 장에 하나만 강조한다',
		PHOTO_TEXT: '사진은 글을 받친다',
		BIG_NUMBER: '87%',
	};
	for (const [layout, text] of Object.entries(emphasized)) {
		const marks = byClass(slideTree(slide(layout)), 'mark');

		assert.equal(marks.length, 1, layout);
		assert.deepEqual(texts(marks[0]), [text], layout);
	}
});

test('사진 꽉(강조가 사진), 구성원, 목차에는 형광펜이 없다', () => {
	for (const layout of ['FULL_PHOTO', 'TEAM', 'AGENDA']) {
		assert.equal(byClass(slideTree(slide(layout)), 'mark').length, 0, layout);
	}
});

test('사용자가 쓴 글자는 문자열 그대로 트리에 들어간다(태그로 바뀌지 않는다)', () => {
	const attack = '<script>alert(1)</script>';

	const tree = slideTree(slide('STATEMENT', { text: attack }));

	assert.deepEqual(texts(tree), [attack]);
	assert.equal(elements(tree).some((node) => node.tag === 'script'), false);
});

test('보기 모드에서는 비어 있는 선택 칸을 그리지 않는다', () => {
	const tree = slideTree(slide('FRONT_COVER', { title: '제목' }));

	assert.deepEqual(texts(tree), ['제목']);
});

test('보기 모드에는 편집용 표시(data-field)와 추가 버튼이 없다', () => {
	for (const layout of Object.keys(FULL)) {
		const nodes = elements(slideTree(slide(layout)));

		assert.equal(nodes.some((node) => 'data-field' in node.attrs), false, layout);
		assert.equal(nodes.some((node) => 'data-action' in node.attrs), false, layout);
	}
});

test('편집 모드에서는 글자 칸마다 data-field가 붙고, 빈 선택 칸은 자리 안내로 보인다', () => {
	const tree = slideTree(slide('FRONT_COVER', { title: '제목' }), { editable: true });

	const fields = elements(tree).filter((node) => 'data-field' in node.attrs);
	assert.deepEqual(fields.map((node) => node.attrs['data-field']), ['title', 'subtitle']);
	const empty = byClass(tree, 'is-empty');
	assert.equal(empty.length, 1);
	assert.equal(empty[0].attrs['data-field'], 'subtitle');
});

test('편집 모드의 구성원·목차 칸은 몇 번째인지까지 data-field에 담는다', () => {
	const team = slideTree(slide('TEAM'), { editable: true });
	const agenda = slideTree(slide('AGENDA'), { editable: true });

	const fieldsOf = (tree) => elements(tree).filter((node) => 'data-field' in node.attrs).map((node) => node.attrs['data-field']);
	assert.deepEqual(fieldsOf(team), ['members.0.name', 'members.0.role', 'members.1.name', 'members.1.role']);
	assert.deepEqual(fieldsOf(agenda), ['items.0', 'items.1', 'items.2']);
});

test('이미지 목록 없이 그리면 이미지 칸은 빈 칸이다(자리는 그대로 있다)', () => {
	const slots = byClass(slideTree(slide('PHOTO_TEXT')), 'image-slot');

	assert.equal(slots.length, 1);
	assert.deepEqual(slots[0].children, []);
});

// ── 이미지 ──

const URL_BASE = 'https://img.example.com/3f2a';

function readyImage(id, extra = {}) {
	return {
		id,
		status: 'READY',
		width: 4000,
		height: 3000,
		dominantColor: '#3a5f7d',
		variants: [480, 1080, 1920].map((width) => ({ width, url: `${URL_BASE}-${id}/${width}.webp` })),
		...extra,
	};
}

const IMAGES = deepFreeze(new Map([[1, readyImage(1)], [2, readyImage(2)], [3, readyImage(3)]]));
const imgs = (tree) => elements(tree).filter((node) => node.tag === 'img');

test('표지 배경, 구성원 사진, 사진 꽉, 사진+글 네 곳 모두 이미지를 <img>로 그린다', () => {
	const expected = { FRONT_COVER: 'cover__image', BACK_COVER: 'cover__image', TEAM: 'member__photo', FULL_PHOTO: 'full-photo__image', PHOTO_TEXT: 'photo-text__image' };
	for (const [layout, slotClass] of Object.entries(expected)) {
		const tree = slideTree(slide(layout), { images: IMAGES });
		const filled = byClass(tree, 'image-slot--filled');

		assert.equal(filled.length, 1, layout);
		assert.ok(filled[0].attrs.class.split(' ').includes(slotClass), layout);
		assert.equal(imgs(filled[0]).length, 1, layout);
	}
});

test('<img>에는 srcset·sizes와 자리를 먼저 잡을 가로세로·대표 색이 들어간다', () => {
	const [img] = imgs(slideTree(slide('FULL_PHOTO'), { images: IMAGES }));

	assert.equal(img.attrs.srcset, `${URL_BASE}-3/480.webp 480w, ${URL_BASE}-3/1080.webp 1080w, ${URL_BASE}-3/1920.webp 1920w`);
	assert.equal(img.attrs.sizes, '100vw');
	assert.equal(img.attrs.src, `${URL_BASE}-3/1080.webp`);
	assert.equal(img.attrs.width, 4000);
	assert.equal(img.attrs.height, 3000);
	assert.equal(img.attrs.alt, '');
	assert.equal(img.attrs.cssVars['--image-color'], '#3a5f7d');
});

test('작게 그리는 화면(2열 썸네일)은 sizes가 작아지고 이미지를 가까워질 때 받는다', () => {
	const [img] = imgs(slideTree(slide('PHOTO_TEXT'), { images: IMAGES, slideVw: 50, lazy: true }));

	assert.equal(img.attrs.sizes, '25vw');
	assert.equal(img.attrs.loading, 'lazy');
	assert.equal(imgs(slideTree(slide('PHOTO_TEXT'), { images: IMAGES }))[0].attrs.loading, null);
});

test('표시 방식과 보일 영역은 칸 안의 상자(비율 네 개)가 되어 CSS 변수로 들어간다', () => {
	const boxOf = (image) => {
		const { cssVars } = imgs(slideTree(slide('FULL_PHOTO', { image }), { images: IMAGES }))[0].attrs;
		return [cssVars['--image-x'], cssVars['--image-y'], cssVars['--image-width'], cssVars['--image-height']];
	};

	// 4:3 이미지를 16:9 칸에. 채우기·가운데: 폭이 꽉 차고 위아래로 넘친다
	assert.deepEqual(boxOf({ imageId: 3 }), [0, -0.166667, 1, 1.333333]);
	// 위쪽 기준: 이미지의 위 끝이 칸의 위 끝
	assert.deepEqual(boxOf({ imageId: 3, fit: 'COVER', crop: { x: 0, y: 0, width: 1, height: 0.75 } }), [0, 0, 1, 1.333333]);
	// 전체 보이기: 높이가 꽉 차고 좌우에 여백
	assert.deepEqual(boxOf({ imageId: 3, fit: 'CONTAIN' }), [0.125, 0, 0.75, 1]);
});

test('구성원 사진은 전체 보이기를 골라도 채우기로 그린다', () => {
	const content = { members: [{ name: '가', image: { imageId: 2, fit: 'CONTAIN' } }] };

	const { cssVars } = imgs(slideTree(slide('TEAM', content), { images: IMAGES }))[0].attrs;

	// 4:3 이미지를 정사각형 칸에 채우면 좌우로 넘친다
	assert.equal(cssVars['--image-height'], 1);
	assert.ok(cssVars['--image-width'] > 1);
});

test('처리 중·실패·목록에 없는 이미지는 그리지 않고 칸만 남긴다', () => {
	const images = new Map([[1, { id: 1, status: 'PROCESSING' }], [2, { id: 2, status: 'FAILED', failureReason: 'DECODE_FAILED' }]]);
	const stateOf = (imageId) => byClass(slideTree(slide('FULL_PHOTO', { image: { imageId } }), { images }), 'image-slot')[0];

	assert.ok(stateOf(1).attrs.class.includes('image-slot--pending'));
	assert.ok(stateOf(2).attrs.class.includes('image-slot--missing'));
	assert.ok(stateOf(99).attrs.class.includes('image-slot--missing'));
	assert.equal(imgs(stateOf(1)).length + imgs(stateOf(2)).length + imgs(stateOf(99)).length, 0);
	assert.deepEqual(texts(stateOf(1)), []);
});

test('검사를 통과하지 못한 주소·색·가로세로는 트리에 들어가지 않는다', () => {
	const attack = '" onerror="alert(1)';
	const noUrl = new Map([[3, readyImage(3, { variants: [{ width: 480, url: 'javascript:alert(1)' }, { width: 1080, url: `https://a.example/x.webp 1w, https://evil.example/y.webp` }] })]]);
	const badExtras = new Map([[3, readyImage(3, { dominantColor: 'red; background: url(https://evil.example)', width: attack, height: attack })]]);

	// 쓸 수 있는 주소가 하나도 없으면 <img>를 만들지 않는다
	assert.equal(imgs(slideTree(slide('FULL_PHOTO'), { images: noUrl })).length, 0);
	// 색과 가로세로가 이상하면 그 값만 빼고 그린다
	const [img] = imgs(slideTree(slide('FULL_PHOTO'), { images: badExtras }));
	assert.equal('--image-color' in img.attrs.cssVars, false);
	assert.equal(img.attrs.width, undefined);
	assert.equal(img.attrs.height, undefined);
	assert.ok(Object.values(img.attrs.cssVars).every((value) => typeof value === 'number' && Number.isFinite(value)));
});

test('그린 트리는 toDom의 검사(허용된 CSS 변수, 값의 모양)를 그대로 통과한다', () => {
	for (const layout of Object.keys(FULL)) {
		const element = toDom(slideTree(slide(layout), { images: IMAGES, editable: true }), fakeDocument());

		assert.equal(element.attributes.class, 'slide', layout);
	}
});

test('편집 모드의 이미지 칸은 누를 수 있고 내용에서의 경로를 적어 둔다', () => {
	const fieldsOf = (layout, content) => elements(slideTree(slide(layout, content), { editable: true, images: IMAGES }))
		.filter((node) => 'data-image' in node.attrs).map((node) => node.attrs['data-image']);

	assert.deepEqual(fieldsOf('FULL_PHOTO'), ['image']);
	assert.deepEqual(fieldsOf('PHOTO_TEXT'), ['image']);
	assert.deepEqual(fieldsOf('FRONT_COVER'), ['image']);
	assert.deepEqual(fieldsOf('TEAM'), ['members.0.image', 'members.1.image']);
	// 보기 모드에는 없다
	assert.equal(elements(slideTree(slide('TEAM'), { images: IMAGES })).filter((node) => 'data-image' in node.attrs).length, 0);
});

test('편집 모드에서 사진이 없는 칸에는 안내가 보인다', () => {
	const hintOf = (content, images) => texts(byClass(slideTree(slide('FULL_PHOTO', content), { editable: true, images }), 'image-slot')[0]);

	assert.deepEqual(hintOf({}, IMAGES), ['사진 넣기']);
	assert.deepEqual(hintOf({ image: { imageId: 9 } }, new Map([[9, { id: 9, status: 'PROCESSING' }]])), ['사진을 처리하고 있어요']);
	assert.deepEqual(hintOf({ image: { imageId: 9 } }, IMAGES), ['사진을 불러올 수 없어요']);
});

test('슬라이드가 그릴 이미지만 따로 꺼낼 수 있다(다음 장 미리 받기)', () => {
	const options = { images: IMAGES, slideVw: 100 };

	const preload = slideImages(slide('PHOTO_TEXT'), options);
	const drawn = imgs(slideTree(slide('PHOTO_TEXT'), options));

	assert.equal(preload.length, 1);
	assert.equal(preload[0].attrs.srcset, drawn[0].attrs.srcset);
	assert.equal(preload[0].attrs.sizes, drawn[0].attrs.sizes);
	assert.deepEqual(slideImages(slide('STATEMENT'), options), []);
});

test('이미지를 그려도 입력(슬라이드, 이미지 목록)을 바꾸지 않는다', () => {
	const frozen = deepFreeze(slide('TEAM'));

	assert.doesNotThrow(() => slideTree(frozen, { images: IMAGES, editable: true }));
});

test('표지의 배경 사진 칸은 사진이 있을 때만 그린다', () => {
	assert.equal(byClass(slideTree(slide('FRONT_COVER')), 'image-slot').length, 1);
	assert.equal(byClass(slideTree(slide('FRONT_COVER', { title: '제목' })), 'image-slot').length, 0);
});

test('구성원은 사람 수를 틀에 적어 두고(크기를 맞추는 데 쓴다) 사람마다 사진 칸이 있다', () => {
	const tree = slideTree(slide('TEAM'));

	assert.equal(byClass(tree, 'team')[0].attrs['data-count'], '2');
	assert.equal(byClass(tree, 'image-slot').length, 2);
});

test('편집 모드의 구성원 페이지에는 6명이 차도 추가 버튼이 있다(7명째를 누르면 화면이 다음 장을 묻는다)', () => {
	const six = { members: Array.from({ length: 6 }, (_, i) => ({ name: `구성원 ${i + 1}` })) };

	const tree = slideTree(slide('TEAM', six), { editable: true });

	const actions = elements(tree).filter((node) => node.attrs['data-action'] === 'add-member');
	assert.equal(actions.length, 1);
	assert.equal(actions[0].tag, 'button');
});

test('편집 모드의 목차는 7개가 차면 추가 버튼을 그리지 않는다', () => {
	const addButtons = (count) => {
		const items = Array.from({ length: count }, (_, i) => `항목 ${i + 1}`);
		return elements(slideTree(slide('AGENDA', { items }), { editable: true }))
			.filter((node) => node.attrs['data-action'] === 'add-item').length;
	};

	assert.equal(addButtons(6), 1);
	assert.equal(addButtons(7), 0);
});

test('강조 글자는 길수록 작은 크기 단계를 받는다', () => {
	const stepOf = (text) => {
		const [node] = byClass(slideTree(slide('STATEMENT', { text })), 'statement__text');
		return Number(node.attrs.class.match(/fit-(\d)/)[1]);
	};

	assert.equal(stepOf('짧은 문장'), 1);
	assert.ok(stepOf('가'.repeat(50)) > stepOf('가'.repeat(10)));
	assert.ok(stepOf('가'.repeat(1000)) >= stepOf('가'.repeat(200)));
	assert.equal(stepOf('가'.repeat(1000)), 4);
});

test('큰 숫자는 글자 수 단계가 더 촘촘하다(훨씬 크게 그리므로)', () => {
	const stepOf = (number) => {
		const [node] = byClass(slideTree(slide('BIG_NUMBER', { number })), 'big-number__number');
		return Number(node.attrs.class.match(/fit-(\d)/)[1]);
	};

	assert.equal(stepOf('87%'), 1);
	assert.equal(stepOf('1,234만'), 2);
	assert.equal(stepOf('1,234,567,890원'), 3);
});

test('같은 입력이면 같은 트리를 돌려주고, 입력을 바꾸지 않는다', () => {
	for (const layout of Object.keys(FULL)) {
		const input = deepFreeze(slide(layout, structuredClone(FULL[layout])));

		assert.deepEqual(slideTree(input, { editable: true }), slideTree(input, { editable: true }), layout);
	}
});

test('내용에 빠진 칸이 있어도(서버가 막지만) 그리다가 죽지 않는다', () => {
	for (const layout of Object.keys(FULL)) {
		assert.doesNotThrow(() => slideTree(slide(layout, {})), layout);
		assert.doesNotThrow(() => slideTree(slide(layout, {}), { editable: true }), layout);
	}
});

test('모르는 레이아웃은 빈 슬라이드로 그린다', () => {
	const tree = slideTree(slide('NO_SUCH_LAYOUT', {}));

	assert.equal(tree.attrs.class, 'slide');
	assert.deepEqual(texts(tree), []);
});
