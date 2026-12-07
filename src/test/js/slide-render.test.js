import assert from 'node:assert/strict';
import { test } from 'node:test';

import { slideTree } from '../../main/resources/static/js/slide-render.js';
import { byClass, deepFreeze, elements, texts } from './support.js';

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

test('이미지 칸은 빈 칸으로 그린다', () => {
	const slots = byClass(slideTree(slide('PHOTO_TEXT')), 'image-slot');

	assert.equal(slots.length, 1);
	assert.deepEqual(slots[0].children, []);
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
