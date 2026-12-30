import assert from 'node:assert/strict';
import { test } from 'node:test';

import {
	emphasisFields, emphasisOf, emphasizedText, movedRange, pickedContent, resumePicking, withEmphasis,
} from '../../main/resources/static/js/emphasis.js';
import { deepFreeze } from './support.js';

// Issue #110 완료 조건 (docs/acceptance.md 2절 "강조 고르기"). 범위는 UTF-16이고 end는 포함하지 않는다.
const TEXT = '메모에서 발표까지 10분'; // 발표까지 = 5~9
const picked = (start, end, field = 'text') => ({ field, start, end });

test('강조를 고를 수 있는 레이아웃은 한 문장과 사진+글이다', () => {
	assert.deepEqual(emphasisFields('STATEMENT'), ['text']);
	assert.deepEqual(emphasisFields('PHOTO_TEXT'), ['text']);
	for (const layout of ['FRONT_COVER', 'BACK_COVER', 'TEAM', 'AGENDA', 'FULL_PHOTO', 'BIG_NUMBER', '모르는 것']) {
		assert.deepEqual(emphasisFields(layout), [], layout);
		assert.equal(emphasisOf(layout, { text: TEXT, number: '1' }), null, layout);
	}
});

test('값이 없으면 첫 글 칸 전체다', () => {
	assert.deepEqual(emphasisOf('STATEMENT', { text: TEXT }), { field: 'text', start: 0, end: 13, whole: true });
	assert.deepEqual(emphasisOf('PHOTO_TEXT', {}), { field: 'text', start: 0, end: 0, whole: true });
});

test('값이 있으면 그 범위이고, 빈칸을 뺀 글 전체를 덮으면 전체다', () => {
	assert.deepEqual(emphasisOf('STATEMENT', { text: TEXT, emphasis: picked(5, 9) }), { ...picked(5, 9), whole: false });
	assert.equal(emphasisOf('STATEMENT', { text: ' 가나\n', emphasis: picked(1, 3) }).whole, true);
});

test('강조의 양 끝에는 빈칸이 없다(빈칸이 든 값이 저장돼 있어도)', () => {
	assert.deepEqual(emphasisOf('STATEMENT', { text: TEXT, emphasis: picked(4, 10) }), { ...picked(5, 9), whole: false });
	assert.deepEqual(emphasisOf('STATEMENT', { text: ' 가나 \n' }), { ...picked(1, 3), whole: true });
	assert.deepEqual(emphasisOf('STATEMENT', { text: '  ' }), { ...picked(0, 0), whole: true });
});

test('글을 벗어난 값은 없는 것으로 본다', () => {
	const whole = emphasisOf('STATEMENT', { text: 'a😀 b' });
	for (const emphasis of [
		picked(0, 99), picked(-1, 1), picked(2, 2), picked(3, 1), picked(0, 1, 'caption'), { field: 'text', start: 0 }, null, [0, 1],
		picked(3, 4), // 빈칸뿐
		picked(0, 2), // 그림 글자의 가운데
	]) {
		assert.deepEqual(emphasisOf('STATEMENT', { text: 'a😀 b', emphasis }), whole, JSON.stringify(emphasis));
	}
});

test('고른 범위를 넣은 새 내용을 돌려주고 원래 내용은 그대로 둔다', () => {
	const content = deepFreeze({ text: TEXT, image: { imageId: 1 } });

	assert.deepEqual(withEmphasis('PHOTO_TEXT', content, picked(5, 9)), { ...content, emphasis: picked(5, 9) });
	assert.deepEqual(withEmphasis('PHOTO_TEXT', { ...content, emphasis: picked(0, 4) }, picked(5, 9)).emphasis, picked(5, 9));
});

test('전체를 고르면 값을 지운다', () => {
	const content = { text: '문장입니다 \n', emphasis: picked(0, 2) };

	assert.deepEqual(withEmphasis('STATEMENT', content, picked(0, 5)), { text: '문장입니다 \n' });
	assert.deepEqual(withEmphasis('STATEMENT', content, picked(0, 7)), { text: '문장입니다 \n' });
});

test('양 끝의 빈칸은 강조에 넣지 않는다', () => {
	const content = deepFreeze({ text: TEXT });

	assert.deepEqual(withEmphasis('STATEMENT', content, picked(4, 10)).emphasis, picked(5, 9));
	assert.equal(withEmphasis('STATEMENT', content, picked(4, 5)), content);
});

test('글을 고치면 강조가 따라간다', () => {
	const cases = [
		['앞에 씀', `내 ${TEXT}`, { start: 7, end: 11 }],
		['뒤에 씀', `${TEXT} 안에`, { start: 5, end: 9 }],
		['안에 씀', '메모에서 발표자료까지 10분', { start: 5, end: 11 }],
		['안에서 지움', '메모에서 발까지 10분', { start: 5, end: 8 }],
		['바로 앞에 씀', '메모에서 첫발표까지 10분', { start: 6, end: 10 }],
		['바로 뒤에 씀', '메모에서 발표까지만 10분', { start: 5, end: 9 }],
		['뒤쪽에 걸쳐 지움', '메모에서 발표', { start: 5, end: 7 }],
		['앞쪽에 걸쳐 지움', '까지 10분', { start: 0, end: 2 }],
		['모두 지움', '메모에서 10분', null],
		['다 비움', '', null],
	];
	for (const [name, after, expected] of cases) {
		assert.deepEqual(movedRange(TEXT, after, { start: 5, end: 9 }), expected, name);
	}
});

test('옮긴 범위의 양 끝에 빈칸이 남지 않는다', () => {
	// "발표까지"에서 "까지"를 지우고 빈칸을 남겼다
	assert.deepEqual(movedRange(TEXT, '메모에서 발표   10분', { start: 5, end: 9 }), { start: 5, end: 7 });
});

test('그림 글자를 고쳐도 글자의 가운데를 가리키지 않는다', () => {
	// 😀와 😁는 UTF-16의 앞 칸이 같다. 앞 칸까지를 "같은 앞부분"으로 보면 글자의 가운데를 가리키게 된다.
	const moved = movedRange('a😀b', 'a😁b', { start: 1, end: 3 });
	assert.ok(moved === null || (moved.start === 1 && moved.end === 3), JSON.stringify(moved));
	// 뒤 칸이 같은 두 글자(U+1F600, U+1FA00)도 같다.
	const tail = movedRange('a\u{1F600}b', 'a\u{1FA00}b', { start: 1, end: 3 });
	assert.ok(tail === null || (tail.start === 1 && tail.end === 3), JSON.stringify(tail));
	assert.deepEqual(movedRange('가 😀나', '가 😁나', { start: 0, end: 1 }), { start: 0, end: 1 });
	assert.deepEqual(movedRange('가😀 나', '가😁 나', { start: 0, end: 3 }), { start: 0, end: 3 });
});

test('강조 버튼에 보일 글은 강조한 글이고 줄바꿈은 빈칸 하나다', () => {
	assert.equal(emphasizedText('STATEMENT', { text: TEXT, emphasis: picked(5, 9) }), '발표까지');
	assert.equal(emphasizedText('STATEMENT', { text: '첫 줄\n\n둘째 줄 ' }), '첫 줄 둘째 줄');
	assert.equal(emphasizedText('BIG_NUMBER', { number: '87%' }), '');
});

// ── 고르는 중 ──

const slide = (extra = {}) => ({ id: 3, layout: 'STATEMENT', content: { text: TEXT }, ...extra });
const picking = deepFreeze({ slideId: 3, layout: 'STATEMENT', content: { text: TEXT, emphasis: picked(5, 9) } });

test('고르는 중에 다시 읽어도 이어서 고른다. 장이 없거나 레이아웃이나 글이 달라졌으면 그만둔다', () => {
	assert.equal(resumePicking(picking, [slide({ id: 1 }), slide()]), picking);
	assert.equal(resumePicking(picking, [slide({ id: 1 })]), null);
	assert.equal(resumePicking(picking, [slide({ content: { text: `${TEXT}!` } })]), null);
	assert.equal(resumePicking(picking, [slide({ layout: 'PHOTO_TEXT', content: { text: TEXT, image: { imageId: 1 } } })]), null);
	assert.equal(resumePicking(null, [slide()]), null);
});

test('바뀐 것이 없으면 저장할 내용이 없다', () => {
	assert.equal(pickedContent(slide({ content: { text: TEXT, emphasis: picked(5, 9) } }), picking), null);
	assert.equal(pickedContent(slide(), { ...picking, content: { text: TEXT } }), null);
});

test('저장할 내용은 지금 장의 내용에 고른 범위만 넣은 것이다(고르는 동안 바뀐 사진은 그대로다)', () => {
	assert.deepEqual(pickedContent(slide(), picking), { text: TEXT, emphasis: picked(5, 9) });
	const photo = { id: 3, layout: 'PHOTO_TEXT', content: { text: TEXT, image: { imageId: 9 }, emphasis: picked(0, 4) } };
	const old = { slideId: 3, layout: 'PHOTO_TEXT', content: { text: TEXT, image: { imageId: 1 }, emphasis: picked(5, 9) } };
	assert.deepEqual(pickedContent(photo, old), { text: TEXT, image: { imageId: 9 }, emphasis: picked(5, 9) });
	assert.deepEqual(pickedContent(photo, { ...old, content: { text: TEXT } }), { text: TEXT, image: { imageId: 9 } });
});
