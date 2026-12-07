import assert from 'node:assert/strict';
import { test } from 'node:test';

import { applyOrder, insertSlide, moveCells, removeSlide, replaceSlide } from '../../main/resources/static/js/deck-ops.js';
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
