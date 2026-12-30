import assert from 'node:assert/strict';
import { test } from 'node:test';

import { showPlayerPage } from '../../main/resources/static/js/player.js';
import { SLIDE_WAIT_MS, imagesReady, replaceSlide, slideTurner } from '../../main/resources/static/js/slide-turn.js';
import { showStagePage, stageView } from '../../main/resources/static/js/stage.js';
import { byClass, texts } from './support.js';

// Issue #98 완료 조건 (docs/acceptance.md "장이 바뀌는 모습").

const later = () => new Promise((resolve) => {
	setImmediate(resolve);
});

// ── 언제 바꾸나 ──

test('새 장은 사진을 그릴 준비가 된 뒤에 보인다', async () => {
	const shown = [];
	let finish;
	const turner = slideTurner({
		draw: (index) => `장 ${index}`,
		show: (...args) => shown.push(args),
		ready: () => new Promise((resolve) => {
			finish = resolve;
		}),
	});

	turner.turn(1, 1);
	await later();
	assert.deepEqual(shown, []);
	assert.equal(turner.target(0), 1, '준비하는 동안 가려는 장');

	finish();
	await later();
	assert.deepEqual(shown, [[1, '장 1', 1]]);
	assert.equal(turner.target(7), 7, '다 바뀐 뒤에는 보고 있는 장');
});

test('준비하는 사이에 또 넘기면 마지막에 넘긴 장만 그린다', async () => {
	const shown = [];
	const finish = [];
	const turner = slideTurner({
		draw: (index) => index,
		show: (index) => shown.push(index),
		ready: () => new Promise((resolve) => {
			finish.push(resolve);
		}),
	});

	turner.turn(1, 1);
	turner.turn(2, 1);
	turner.turn(3, 1);
	// 늦게 시작한 것이 먼저 끝나도, 먼저 시작한 것이 뒤늦게 덮지 않는다
	finish[2]();
	await later();
	finish[0]();
	finish[1]();
	await later();

	assert.deepEqual(shown, [3]);
});

test('화면 전체를 다시 그려 취소하면 준비하던 장은 그리지 않는다', async () => {
	const shown = [];
	const turner = slideTurner({ draw: (index) => index, show: (index) => shown.push(index), ready: later });

	turner.turn(1, 1);
	turner.cancel();
	await later();
	await later();

	assert.deepEqual(shown, []);
	assert.equal(turner.target(0), 0);
});

const withImages = (...images) => ({ querySelectorAll: () => images });

test('사진이 모두 준비되면 기다림이 끝난다. 불러오지 못한 사진이 있어도 끝난다', async () => {
	const started = Date.now();
	await imagesReady(withImages({ decode: async () => {} }, { decode: () => Promise.reject(new Error('받지 못함')) }), 60_000);
	await imagesReady(withImages(), 60_000);
	assert.ok(Date.now() - started < 1000);
});

test('사진 준비는 150ms까지만 기다린다', async () => {
	assert.equal(SLIDE_WAIT_MS, 150);
	const started = Date.now();
	await imagesReady(withImages({ decode: () => new Promise(() => {}) }));
	const waited = Date.now() - started;
	assert.ok(waited >= SLIDE_WAIT_MS - 5 && waited < 1000, `${waited}ms`);
});

// ── 무엇을 바꾸나 ──
// 브라우저 없이, 화면의 요소를 흉내 낸 값으로 본다. 없는 것을 건드리면(예: 화면 전체 바꾸기) 테스트가 실패한다.

function fakeSlide(animations = []) {
	const classes = new Set();
	return {
		classes, inert: false, removed: false,
		classList: { add: (name) => classes.add(name), remove: (...names) => names.forEach((name) => classes.delete(name)) },
		getAnimations: () => animations,
		remove() {
			this.removed = true;
		},
	};
}

function fakeHost(...slides) {
	return { children: slides, append(slide) {
		this.children = [...this.children, slide];
	} };
}

test('새 장이 앞 장을 덮으며 들어오고, 다 들어온 뒤에 앞 장을 치운다', async () => {
	let finish;
	const before = fakeSlide();
	const next = fakeSlide([{ finished: new Promise((resolve) => {
		finish = resolve;
	}) }]);
	const host = fakeHost(before);

	replaceSlide(host, next, 1);
	await later();
	assert.deepEqual(host.children, [before, next]);
	assert.equal(before.inert, true, '덮이는 장은 누를 수 없다');
	assert.equal(before.removed, false);
	assert.deepEqual([...next.classes], ['slide--from-right']);

	finish();
	await later();
	assert.equal(before.removed, true);
	assert.deepEqual([...next.classes], []);
});

test('이전 장으로 가면 왼쪽에서 들어온다. 움직임이 없으면(동작 줄이기) 앞 장을 바로 치운다', async () => {
	const before = fakeSlide();
	const next = fakeSlide();

	replaceSlide(fakeHost(before), next, -1);
	assert.deepEqual([...next.classes], ['slide--from-left']);
	await later();
	assert.equal(before.removed, true);
});

const SLIDES = [
	{ id: 1, position: 0, layout: 'FRONT_COVER', content: { title: '앞표지' } },
	{ id: 2, position: 1, layout: 'STATEMENT', content: { text: '글이 스무 자보다 길어서 다듬기를 쓸 수 있는 문장이에요' } },
	{ id: 3, position: 2, layout: 'BIG_NUMBER', content: { number: '87%' } },
	{ id: 4, position: 3, layout: 'BACK_COVER', content: { message: '뒷표지' } },
];

function fakeScreen(parts) {
	return { querySelector: (selector) => {
		assert.ok(selector in parts, `건드리면 안 되는 곳: ${selector}`);
		return parts[selector];
	} };
}

test('재생 화면은 슬라이드, 순서, 미리 받을 사진만 바꾸고 버튼은 켜고 끄기만 한다', () => {
	const parts = {
		'.player__slide': fakeHost(fakeSlide()),
		'.player__preload': { replaceChildren() {} },
		'.player__count': { textContent: '3 / 4' },
		'[data-key="prev"]': { disabled: false },
		'[data-key="next"]': { disabled: false },
	};
	const next = fakeSlide();

	showPlayerPage(fakeScreen(parts), { slides: SLIDES, index: 3 }, next, 1);

	assert.equal(parts['.player__slide'].children.at(-1), next);
	assert.equal(parts['.player__count'].textContent, '4 / 4');
	assert.equal(parts['[data-key="prev"]'].disabled, false);
	assert.equal(parts['[data-key="next"]'].disabled, true);
});

test('편집 화면은 슬라이드와 아래 줄의 글자만 바꾸고 버튼은 같은 요소로 남긴다', () => {
	const label = { textContent: '' };
	const attributes = {};
	const layout = { hidden: true, querySelector: () => label, setAttribute: (name, value) => {
		attributes[name] = value;
	} };
	const parts = {
		'.stage__slide': fakeHost(fakeSlide()),
		'.stage__preload': { replaceChildren() {} },
		'.stage__count': { textContent: '' },
		'.stage__progress': { value: 1 },
		'.stage__name': { textContent: '', hidden: false },
		'[data-key="layout"]': layout,
		'[data-key="polish"]': { hidden: true },
	};
	const screen = fakeScreen(parts);

	showStagePage(screen, { slides: SLIDES, index: 1 }, fakeSlide(), 1);
	assert.equal(parts['.stage__count'].textContent, '2 / 4');
	assert.equal(parts['.stage__progress'].value, 2);
	assert.equal(label.textContent, '한 문장');
	assert.equal(attributes['aria-label'], '한 문장, 레이아웃 바꾸기');
	assert.deepEqual([parts['.stage__name'].hidden, layout.hidden, parts['[data-key="polish"]'].hidden], [true, false, false]);

	showStagePage(screen, { slides: SLIDES, index: 3 }, fakeSlide(), 1);
	assert.equal(parts['.stage__name'].textContent, '뒷표지');
	assert.deepEqual([parts['.stage__name'].hidden, layout.hidden, parts['[data-key="polish"]'].hidden], [false, true, true]);
});

test('쪽 표시는 순서와 진행 막대이고, 슬라이드 아래 줄에는 순서가 없다', () => {
	const tree = stageView({ slides: SLIDES, index: 2 }, {}, {});
	const [pager] = byClass(tree, 'stage__pager');
	const [progress] = byClass(pager, 'stage__progress');

	assert.deepEqual(texts(pager), ['3 / 4']);
	assert.deepEqual([progress.tag, progress.attrs.value, progress.attrs.max], ['progress', 3, '4']);
	assert.ok(texts(byClass(tree, 'stage__caption')[0]).every((text) => !text.includes('/')));
});
