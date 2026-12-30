import assert from 'node:assert/strict';
import { test } from 'node:test';

import {
	boundaryAt, follow, fromRange, keepLine, letterAt, splitLetters, startDrag, stepEdge, toRange, wordAt,
} from '../../main/resources/static/js/emphasis-drag.js';

// Issue #110 완료 조건 (docs/acceptance.md 2절 "강조 고르기"). 여기의 자리는 모두 보이는 글자 단위다.
const letters = splitLetters('메모에서 발표까지 10분'); // 발표까지 = 5~9, 10분 = 10~13
const drag = (side, range, ...boundaries) => boundaries.reduce(follow, startDrag(letters, side, range)).range;

// ── 손잡이 ──

test('밖으로 끌면 단어씩 넓어지고, 새 단어는 두 글자를 지나야 넓어진다', () => {
	assert.deepEqual(drag('end', { start: 5, end: 9 }, 10, 11), { start: 5, end: 9 });
	assert.deepEqual(drag('end', { start: 5, end: 9 }, 10, 11, 12), { start: 5, end: 13 });
	assert.deepEqual(drag('start', { start: 5, end: 9 }, 4, 3, 2), { start: 0, end: 9 });
});

test('안으로 끌면 한 글자씩 줄고, 단어 끝까지는 한 글자씩 돌아온다', () => {
	assert.deepEqual(drag('end', { start: 5, end: 9 }, 8), { start: 5, end: 8 });
	assert.deepEqual(drag('end', { start: 5, end: 9 }, 8, 7, 8), { start: 5, end: 8 });
	assert.deepEqual(drag('end', { start: 5, end: 9 }, 8, 7, 8, 9), { start: 5, end: 9 });
	// 단어 끝으로 앞서간 뒤에 줄이면, 앞서간 거리를 지켜 한 글자만 준다
	assert.deepEqual(drag('end', { start: 5, end: 9 }, 12, 11), { start: 5, end: 12 });
	assert.deepEqual(drag('start', { start: 5, end: 9 }, 6), { start: 6, end: 9 });
});

test('두 손잡이는 엇갈리지 않고 한 글자는 남는다', () => {
	assert.deepEqual(drag('end', { start: 5, end: 9 }, 4, 0), { start: 5, end: 6 });
	assert.deepEqual(drag('start', { start: 5, end: 9 }, 13), { start: 8, end: 9 });
});

test('빠르게 지나가도 지나온 단어는 모두 들어간다', () => {
	const three = splitLetters('가나 다라 마바');

	assert.deepEqual(follow(startDrag(three, 'end', { start: 0, end: 2 }), 6).range, { start: 0, end: 5 });
	assert.deepEqual(follow(startDrag(three, 'start', { start: 6, end: 8 }), 2).range, { start: 3, end: 8 });
});

test('한 글자뿐인 단어는 그 글자를 지나면 넓어진다', () => {
	const short = splitLetters('가나 다 라마');

	assert.deepEqual(follow(startDrag(short, 'end', { start: 0, end: 2 }), 4).range, { start: 0, end: 4 });
});

test('끌기 상태는 새 값으로 돌려주고 받은 것을 바꾸지 않는다', () => {
	const before = Object.freeze(startDrag(letters, 'end', { start: 5, end: 9 }));

	assert.notEqual(follow(before, 8), before);
	assert.deepEqual(before.range, { start: 5, end: 9 });
});

// ── 키보드 ──

test('키보드: 한 글자, 단어씩 움직이고 끝에서 멈춘다', () => {
	const range = { start: 5, end: 9 };

	assert.deepEqual(stepEdge(letters, 'end', range, -1, false), { start: 5, end: 8 });
	assert.deepEqual(stepEdge(letters, 'start', range, 1, false), { start: 6, end: 9 });
	// 띄어쓰기에서 멈추지 않는다(빈칸은 강조의 끝이 될 수 없어서 멈추면 더 나아가지 못한다)
	assert.deepEqual(stepEdge(letters, 'end', range, 1, false), { start: 5, end: 11 });
	assert.deepEqual(stepEdge(letters, 'start', range, -1, false), { start: 3, end: 9 });
	assert.deepEqual(stepEdge(letters, 'end', { start: 5, end: 11 }, -1, false), { start: 5, end: 9 });

	assert.deepEqual(stepEdge(letters, 'end', range, 1, true), { start: 5, end: 13 });
	assert.deepEqual(stepEdge(letters, 'start', range, -1, true), { start: 0, end: 9 });
	assert.deepEqual(stepEdge(letters, 'end', { start: 0, end: 13 }, -1, true), { start: 0, end: 9 });
	assert.deepEqual(stepEdge(letters, 'start', { start: 0, end: 13 }, 1, true), { start: 5, end: 13 });

	assert.deepEqual(stepEdge(letters, 'end', { start: 5, end: 13 }, 1, false), { start: 5, end: 13 });
	assert.deepEqual(stepEdge(letters, 'start', { start: 0, end: 13 }, -1, true), { start: 0, end: 13 });
	assert.deepEqual(stepEdge(letters, 'end', { start: 5, end: 6 }, -1, false), { start: 5, end: 6 });
	assert.deepEqual(stepEdge(letters, 'end', { start: 5, end: 9 }, -1, true), { start: 5, end: 6 });
	assert.deepEqual(stepEdge(splitLetters('가나  '), 'end', { start: 0, end: 2 }, 1, false), { start: 0, end: 2 });
});

// ── 단어와 글자 ──

test('빈칸을 누르면 앞 단어 하나다', () => {
	assert.deepEqual(wordAt(letters, 6), { start: 5, end: 9 });
	assert.deepEqual(wordAt(letters, 4), { start: 0, end: 4 });
	assert.deepEqual(wordAt(splitLetters(' 가나'), 0), { start: 1, end: 3 });
	assert.equal(wordAt(splitLetters('  '), 0), null);
});

test('그림 글자는 한 글자다', () => {
	const text = 'a👨‍👩‍👧b';
	const family = splitLetters(text);

	assert.equal(family.length, 3);
	assert.deepEqual(toRange(family, { start: 1, end: 2 }), { start: 1, end: text.length - 1 });
	for (const range of [{ start: 0, end: 1 }, { start: 1, end: 2 }, { start: 0, end: 3 }]) {
		assert.deepEqual(fromRange(family, toRange(family, range)), range);
	}
	// 그림 글자의 가운데를 가리키는 값은 그 글자를 모두 담는다
	assert.deepEqual(fromRange(family, { start: 3, end: 4 }), { start: 1, end: 2 });
});

// ── 화면의 자리 ── 글자 폭 10px, 줄 높이 20px, 줄 사이 5px. 첫 줄 0~20, 둘째 줄 25~45.

const line = (top, from, to) => ({
	field: 'text', top, bottom: top + 20, letters: Array.from({ length: to - from }, (_, i) => ({ index: from + i, left: i * 10, right: i * 10 + 10 })),
});
const LINES = [line(0, 0, 5), line(25, 5, 13)];

test('누른 자리에서 가까운 줄을 먼저 고르고 그 줄에서 가까운 글자를 고른다', () => {
	assert.deepEqual(letterAt(LINES, 12, 10), { line: LINES[0], index: 1 });
	assert.deepEqual(letterAt(LINES, 12, 30), { line: LINES[1], index: 6 });
	// 짧은 줄의 오른쪽 빈 곳은 그 줄의 끝 글자다
	assert.deepEqual(letterAt(LINES, 75, 10), { line: LINES[0], index: 4 });
	assert.equal(letterAt([], 0, 0), null);
});

test('글에서 24px 넘게 떨어진 곳은 글자를 누른 것이 아니다', () => {
	assert.equal(letterAt(LINES, 50 + 24, 10, 24).index, 4);
	assert.equal(letterAt(LINES, 50 + 25, 10, 24), null);
	assert.equal(letterAt(LINES, 5, 45 + 24, 24).index, 5);
	assert.equal(letterAt(LINES, 5, 45 + 25, 24), null);
});

test('반대쪽 손잡이를 지나쳤다가 돌아와도 한 글자씩 돌아온다', () => {
	const ends = (side, range, path) => path.map((_, index) => drag(side, range, ...path.slice(0, index + 1)));

	assert.deepEqual(ends('end', { start: 5, end: 9 }, [8, 7, 6, 5, 4, 5, 6, 7, 8, 9]).map((range) => range.end), [8, 7, 6, 6, 6, 6, 6, 7, 8, 9]);
	assert.deepEqual(ends('start', { start: 5, end: 9 }, [6, 7, 8, 9, 10, 9, 8, 7, 6, 5]).map((range) => range.start), [6, 7, 8, 8, 8, 8, 8, 7, 6, 5]);
});

test('글자 사이의 자리: 글자의 가운데보다 왼쪽이면 그 글자 앞이다', () => {
	assert.equal(boundaryAt(LINES[1], -50), 5);
	assert.equal(boundaryAt(LINES[1], 14), 6);
	assert.equal(boundaryAt(LINES[1], 16), 7);
	assert.equal(boundaryAt(LINES[1], 500), 13);
});

test('줄은 높이의 35%를 넘게 벗어났을 때만 바뀐다', () => {
	assert.equal(keepLine(LINES, LINES[0], 20 + 7), LINES[0]);
	assert.equal(keepLine(LINES, LINES[0], 20 + 8), LINES[1]);
	assert.equal(keepLine(LINES, LINES[1], 25 - 7), LINES[1]);
	assert.equal(keepLine(LINES, LINES[1], 25 - 8), LINES[0]);
	assert.equal(keepLine(LINES, LINES[1], 500), LINES[1]);
});
