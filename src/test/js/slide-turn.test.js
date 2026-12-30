import assert from 'node:assert/strict';
import { test } from 'node:test';

import { showPlayerPage } from '../../main/resources/static/js/player.js';
import { SLIDE_WAIT_MS, imagesReady, replaceSlide, slideTurner } from '../../main/resources/static/js/slide-turn.js';
import { showStagePage, showPicking, showStageTools, stageView, topbar } from '../../main/resources/static/js/stage.js';
import { byClass, elements, texts } from './support.js';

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

test('편집 화면은 슬라이드와 그 장에 딸린 버튼의 상태만 바꾸고 버튼은 같은 요소로 남긴다', () => {
	const attributes = {};
	const layout = { disabled: true, setAttribute: (name, value) => {
		attributes[name] = value;
	} };
	const parts = {
		'.stage__slide': fakeHost(fakeSlide()),
		'.stage__preload': { replaceChildren() {} },
		'.stage__count': { textContent: '' },
		'.stage__progress': { value: 1 },
		'[data-key="layout"]': layout,
		'[data-key="polish"]': { hidden: true },
		'[data-key="emphasis"]': { hidden: true },
		'.stage__emphasized': { textContent: '' },
	};
	const screen = fakeScreen(parts);

	showStagePage(screen, { slides: SLIDES, index: 1 }, fakeSlide(), 1);
	assert.equal(parts['.stage__count'].textContent, '2 / 4');
	assert.equal(parts['.stage__progress'].value, 2);
	assert.equal(attributes['aria-label'], '레이아웃 바꾸기, 지금은 한 문장');
	assert.deepEqual([layout.disabled, parts['[data-key="polish"]'].hidden], [false, false]);
	assert.equal(parts['[data-key="emphasis"]'].hidden, false);
	assert.equal(parts['.stage__emphasized'].textContent, SLIDES[1].content.text);

	showStagePage(screen, { slides: SLIDES, index: 3 }, fakeSlide(), 1);
	assert.equal(attributes['aria-label'], '레이아웃 바꾸기, 지금은 뒷표지');
	assert.deepEqual([layout.disabled, parts['[data-key="polish"]'].hidden], [true, true]);
	assert.equal(parts['[data-key="emphasis"]'].hidden, true);
});

test('글을 고쳐 길어지면 화면 전체를 다시 그리지 않고 [글 다듬기]가 나타난다', () => {
	const polish = { hidden: true };
	const screen = fakeScreen({
		'[data-key="layout"]': { disabled: false, setAttribute() {} },
		'[data-key="polish"]': polish,
		'[data-key="emphasis"]': {},
		'.stage__emphasized': {},
	});

	showStageTools(screen, SLIDES[1]);
	assert.equal(polish.hidden, false);
	showStageTools(screen, { ...SLIDES[1], content: { text: '짧은 글' } });
	assert.equal(polish.hidden, true);
});

test('위 툴바는 홈, 제목, 레이아웃, 내보내기이고 바꿀 수 없는 장에서도 레이아웃의 자리는 그대로다', () => {
	const actions = { rename() {}, changeLayout() {}, openExport() {} };
	for (const [layout, changeable] of [['STATEMENT', true], ['BACK_COVER', false], ['STATEMENT', false]]) {
		const tree = topbar({ title: '분기 보고', layout, changeable }, actions);
		const buttons = tree.children;

		assert.deepEqual(buttons.map((node) => texts(node).join('')), ['홈', '분기 보고', '레이아웃', '내보내기']);
		assert.equal(buttons[2].attrs.disabled, !changeable);
		assert.ok(!buttons[2].attrs.hidden);
		assert.deepEqual(buttons.slice(1).map((node) => node.attrs.onclick), [actions.rename, actions.changeLayout, actions.openExport]);
	}
	const cover = topbar({ title: '분기 보고', layout: 'BACK_COVER', changeable: false }, actions);
	assert.equal(cover.children[2].attrs['aria-label'], '레이아웃 바꾸기, 지금은 뒷표지');
});

test('강조 버튼은 지금 강조한 글을 보여 주고, 고를 수 없는 장에는 없다', () => {
	const emphasisButton = (slide) => elements(stageView({ slides: [slide], index: 0 }, {}, {})).find((node) => node.attrs['data-key'] === 'emphasis');
	const picked = { ...SLIDES[1], content: { text: '메모에서 발표까지', emphasis: { field: 'text', start: 5, end: 9 } } };

	assert.deepEqual(texts(emphasisButton(picked)), ['강조', '발표까지']);
	assert.equal(emphasisButton(picked).attrs.hidden, false);
	for (const slide of [SLIDES[0], SLIDES[2], SLIDES[3]]) {
		assert.equal(emphasisButton(slide).attrs.hidden, true, slide.layout);
	}
});

test('고르는 화면으로 들어가고 나올 때 두 모양의 막대를 숨기고 보이기만 한다', () => {
	const bars = [{ dataset: { mode: 'edit' }, hidden: false }, { dataset: { mode: 'pick' }, hidden: true }];
	const classes = {};
	const screen = { querySelectorAll: () => bars, classList: { toggle: (name, on) => {
		classes[name] = on;
	} } };

	showPicking(screen, true);
	assert.deepEqual([bars[0].hidden, bars[1].hidden, classes['is-picking']], [true, false, true]);
	showPicking(screen, false);
	assert.deepEqual([bars[0].hidden, bars[1].hidden, classes['is-picking']], [false, true, false]);
});

test('강조를 고르는 동안 슬라이드 아래 줄은 자리만 지키고 글자가 없다', () => {
	const rows = byClass(stageView({ slides: SLIDES, index: 1 }, {}, {}), 'stage__caption');

	assert.deepEqual(rows.map((row) => row.attrs['data-mode']), ['edit', 'pick']);
	assert.deepEqual(texts(rows[1]), []);
});

test('슬라이드 아래 줄에는 레이아웃이 없다', () => {
	const tree = stageView({ slides: SLIDES, index: 1 }, {}, {});

	assert.equal(elements(tree).some((node) => node.attrs['data-key'] === 'layout'), false);
	assert.ok(texts(byClass(tree, 'stage__caption')[0]).every((text) => !text.includes('한 문장')));
});

test('쪽 표시는 순서와 진행 막대이고, 슬라이드 아래 줄에는 순서가 없다', () => {
	const tree = stageView({ slides: SLIDES, index: 2 }, {}, {});
	const [pager] = byClass(tree, 'stage__pager');
	const [progress] = byClass(pager, 'stage__progress');

	assert.deepEqual(texts(pager), ['3 / 4']);
	assert.deepEqual([progress.tag, progress.attrs.value, progress.attrs.max], ['progress', 3, '4']);
	assert.ok(texts(byClass(tree, 'stage__caption')[0]).every((text) => !text.includes('/')));
});
