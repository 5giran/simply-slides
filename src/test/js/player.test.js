import assert from 'node:assert/strict';
import { test } from 'node:test';

import { playerView, stepIndex } from '../../main/resources/static/js/player.js';
import { byClass, deepFreeze, elements, texts } from './support.js';

// 재생 화면이 받는 슬라이드: 앞표지 + 한 문장 n장 + 뒷표지
function deck(middle = 3) {
	return deepFreeze([
		{ id: 1, position: 0, layout: 'FRONT_COVER', content: { title: '앞표지' } },
		...Array.from({ length: middle }, (_, i) => ({ id: 10 + i, position: i + 1, layout: 'STATEMENT', content: { text: `문장 ${i + 1}` } })),
		{ id: 2, position: middle + 1, layout: 'BACK_COVER', content: { message: '뒷표지' } },
	]);
}

const noop = () => {};
const actions = { prev: noop, next: noop, toggleMode: noop, tapStage: noop, pressStage: noop, releaseStage: noop };
const buttons = (tree) => elements(tree).filter((node) => node.tag === 'button');
const labels = (tree) => buttons(tree).map((node) => texts(node).join(''));
const buttonOf = (tree, label) => buttons(tree).find((node) => texts(node).join('') === label);

test('장 넘기기는 첫 장과 마지막 장에서 멈춘다', () => {
	assert.equal(stepIndex(0, 1, 5), 1);
	assert.equal(stepIndex(4, 1, 5), 4);
	assert.equal(stepIndex(0, -1, 5), 0);
	assert.equal(stepIndex(3, -1, 5), 2);
});

test('한 장씩 보기는 현재 장 하나만 그리고 아래에 순서를 보여 준다', () => {
	const tree = playerView({ slides: deck(), index: 2, mode: 'single' }, actions);

	assert.equal(byClass(tree, 'slide').length, 1);
	assert.ok(texts(tree).includes('문장 2'));
	assert.deepEqual(texts(byClass(tree, 'player__count')[0]), ['3 / 5']);
});

test('재생 화면의 슬라이드에는 편집용 칸과 추가 버튼이 없다(읽기 전용)', () => {
	const slides = deepFreeze([{ id: 1, position: 0, layout: 'TEAM', content: { members: [{ name: '김하나' }] } }]);

	const tree = playerView({ slides, index: 0, mode: 'single' }, actions);

	assert.equal(elements(tree).filter((node) => 'data-field' in node.attrs || 'data-action' in node.attrs).length, 0);
});

test('화면 어디를 눌러도 다음 장으로 가도록 누르기는 슬라이드 바깥 틀이 받는다', () => {
	const tapStage = () => {};

	const tree = playerView({ slides: deck(), index: 0, mode: 'single' }, { ...actions, tapStage });

	assert.equal(byClass(tree, 'player__stage')[0].attrs.onclick, tapStage);
});

test('첫 장에서는 이전, 마지막 장에서는 다음을 누를 수 없다', () => {
	const first = playerView({ slides: deck(), index: 0, mode: 'single' }, actions);
	const last = playerView({ slides: deck(), index: 4, mode: 'single' }, actions);

	assert.equal(buttonOf(first, '이전').attrs.disabled, true);
	assert.equal(buttonOf(first, '다음').attrs.disabled, false);
	assert.equal(buttonOf(last, '이전').attrs.disabled, false);
	assert.equal(buttonOf(last, '다음').attrs.disabled, true);
});

test('종료 버튼은 돌아갈 곳이 있을 때만 있다(공유 보기에는 없다)', () => {
	const state = { slides: deck(), index: 0, mode: 'single' };

	assert.deepEqual(labels(playerView(state, actions)), ['이전', '다음', '스크롤']);
	assert.deepEqual(labels(playerView(state, { ...actions, exit: noop })), ['이전', '다음', '스크롤', '종료']);
});

test('스크롤 보기는 모든 장을 순서대로 그리고 한 장씩 보기로 돌아가는 버튼을 둔다', () => {
	const tree = playerView({ slides: deck(), index: 1, mode: 'scroll' }, { ...actions, exit: noop });

	assert.deepEqual(byClass(tree, 'player__page').map((page) => page.attrs['data-index']), ['0', '1', '2', '3', '4']);
	assert.equal(byClass(tree, 'slide').length, 5);
	assert.deepEqual(labels(tree), ['한 장씩', '종료']);
	assert.deepEqual(texts(byClass(tree, 'player__count')[0]), ['전체 5장']);
});

test('스크롤 보기는 시작하는 장의 앞뒤 한 장만 바로 그리고 나머지는 화면에 가까워질 때 그린다', () => {
	const tree = playerView({ slides: deck(8), index: 4, mode: 'scroll' }, actions);

	const eager = byClass(tree, 'player__page')
		.filter((page) => !page.attrs.class.includes('player__page--deferred'))
		.map((page) => page.attrs['data-index']);
	assert.deepEqual(eager, ['3', '4', '5']);
});

test('슬라이드 글자는 재생 화면에서도 글자로만 들어간다', () => {
	const slides = deepFreeze([{ id: 1, position: 0, layout: 'STATEMENT', content: { text: '<img src=x onerror=alert(1)>' } }]);

	const tree = playerView({ slides, index: 0, mode: 'scroll' }, actions);

	assert.ok(texts(tree).includes('<img src=x onerror=alert(1)>'));
	assert.equal(elements(tree).filter((node) => node.tag === 'img').length, 0);
});
