import assert from 'node:assert/strict';
import { test } from 'node:test';

import { applyOrder, insertSlide, moveCells, photoSlideAfter, positionAfter, removeSlide, replaceSlide } from '../../main/resources/static/js/deck-ops.js';
import { deepFreeze } from './support.js';

// [앞표지, A, B, C, 뒷표지]
function deck() {
	return deepFreeze([
		{ id: 10, position: 0, layout: 'FRONT_COVER', content: {} },
		{ id: 11, position: 1, layout: 'STATEMENT', content: { text: 'A' } },
		{ id: 12, position: 2, layout: 'STATEMENT', content: { text: 'B' } },
		{ id: 13, position: 3, layout: 'STATEMENT', content: { text: 'C' } },
		{ id: 14, position: 4, layout: 'BACK_COVER', content: {} },
	]);
}

const ids = (slides) => slides.map((slide) => slide.id);
const positions = (slides) => slides.map((slide) => slide.position);

test('서버가 돌려준 새 슬라이드를 그 자리에 끼우고 뒤를 한 칸씩 민다', () => {
	const added = { id: 20, position: 2, layout: 'STATEMENT', content: { text: '새 장' } };

	const slides = insertSlide(deck(), added);

	assert.deepEqual(ids(slides), [10, 11, 20, 12, 13, 14]);
	assert.deepEqual(positions(slides), [0, 1, 2, 3, 4, 5]);
});

test('슬라이드를 지우면 순서가 빈틈없이 다시 이어진다', () => {
	const slides = removeSlide(deck(), 12);

	assert.deepEqual(ids(slides), [10, 11, 13, 14]);
	assert.deepEqual(positions(slides), [0, 1, 2, 3]);
});

test('슬라이드 하나의 내용만 바꾼다', () => {
	const slides = replaceSlide(deck(), { id: 12, position: 2, layout: 'STATEMENT', content: { text: '고침' } });

	assert.equal(slides[2].content.text, '고침');
	assert.equal(slides[1].content.text, 'A');
});

test('순서 변경 응답(슬라이드 ID와 자리 목록)대로 다시 줄 세운다', () => {
	// C를 1번 자리로: [앞표지, C, A, B, 뒷표지]
	const order = [{ id: 10, position: 0 }, { id: 13, position: 1 }, { id: 11, position: 2 }, { id: 12, position: 3 }, { id: 14, position: 4 }];

	const slides = applyOrder(deck(), order);

	assert.deepEqual(ids(slides), [10, 13, 11, 12, 14]);
	assert.deepEqual(positions(slides), [0, 1, 2, 3, 4]);
});

test('옮기기: 옮길 슬라이드를 뺀 줄에서, 앞표지 뒤부터 뒷표지 앞까지 들어갈 자리(빈 칸)가 생긴다', () => {
	const cells = moveCells(deck(), 12);

	assert.deepEqual(cells.map((cell) => (cell.slot ? `자리${cell.position}` : cell.slide.id)), [
		10, '자리1', 11, '자리2', 13, '자리3', 14,
	]);
});

test('옮기기: 빈 칸의 자리 번호는 서버의 "N번째 자리로"와 같고, 표지 자리(0번과 마지막)는 없다', () => {
	const targets = moveCells(deck(), 11).filter((cell) => cell.slot).map((cell) => cell.position);

	assert.deepEqual(targets, [1, 2, 3]);
});

test('옮기기: 지금 있는 자리의 빈 칸에는 표시가 붙는다', () => {
	const current = moveCells(deck(), 12).filter((cell) => cell.slot && cell.current);

	assert.deepEqual(current.map((cell) => cell.position), [2]);
});

test('새 장은 보고 있는 장 바로 뒤에 들어가고, 뒷표지를 보고 있으면 뒷표지 앞에 들어간다', () => {
	assert.equal(positionAfter(deck(), 0), 1);
	assert.equal(positionAfter(deck(), 2), 3);
	assert.equal(positionAfter(deck(), 4), 4);
});

// ── 사진 칸이 없는 장에서 사진 고르기 ──

// [앞표지, 한 문장, 큰 숫자, 목차, 사진+글, 구성원, 뒷표지]
function mixedDeck() {
	return deepFreeze([
		{ id: 10, position: 0, layout: 'FRONT_COVER', content: { title: '제목' } },
		{ id: 11, position: 1, layout: 'STATEMENT', content: { text: '문장' } },
		{ id: 12, position: 2, layout: 'BIG_NUMBER', content: { number: '87%' } },
		{ id: 13, position: 3, layout: 'AGENDA', content: { items: ['배경'] } },
		{ id: 14, position: 4, layout: 'PHOTO_TEXT', content: { image: { imageId: 1 }, text: '글' } },
		{ id: 15, position: 5, layout: 'TEAM', content: { members: [{ name: '이름' }] } },
		{ id: 16, position: 6, layout: 'BACK_COVER', content: { message: '감사합니다' } },
	]);
}

test('사진 칸이 없는 장에서 사진을 고르면 그 사진이 든 "사진 꽉" 장이 지금 장 바로 뒤에 만들어진다', () => {
	const slides = mixedDeck();

	const request = photoSlideAfter(slides, 11, 77);

	// 서버에 보낼 "장 추가" 요청: 사진 꽉 + 고른 사진 + 지금 장(1번 자리) 바로 뒤
	assert.deepEqual(request, { layout: 'FULL_PHOTO', content: { image: { imageId: 77 } }, position: 2 });

	// 서버가 돌려준 장을 끼우면 지금 장 바로 뒤가 그 사진이 든 사진 꽉 장이다.
	const after = insertSlide(slides, { id: 20, ...request });
	assert.deepEqual(ids(after), [10, 11, 20, 12, 13, 14, 15, 16]);
	assert.equal(after[2].layout, 'FULL_PHOTO');
	assert.equal(after[2].content.image.imageId, 77);
});

test('사진 칸이 없는 레이아웃(한 문장, 큰 숫자, 목차)은 모두 그렇게 된다', () => {
	const slides = mixedDeck();

	assert.deepEqual([11, 12, 13].map((slideId) => photoSlideAfter(slides, slideId, 77)?.position), [2, 3, 4]);
});

test('사진 칸이 있는 장(표지, 사진+글, 구성원)에서는 새 장을 만들지 않는다(그 칸에 넣는다)', () => {
	const slides = mixedDeck();

	assert.deepEqual([10, 14, 15, 16].map((slideId) => photoSlideAfter(slides, slideId, 77)), [null, null, null, null]);
});

test('고르는 사이에 그 장이 없어졌으면 새 장을 만들지 않는다', () => {
	assert.equal(photoSlideAfter(mixedDeck(), 999, 77), null);
});
