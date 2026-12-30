import assert from 'node:assert/strict';
import { test } from 'node:test';

import { askStart, playerView, stepIndex } from '../../main/resources/static/js/player.js';
import { byClass, deepFreeze, elements, texts } from './support.js';

// 재생 화면이 받는 슬라이드: 앞표지 + 한 문장 n장 + 뒷표지
function deck(middle = 3) {
	return deepFreeze([
		{ id: 1, position: 0, layout: 'FRONT_COVER', content: { title: '앞표지' } },
		...Array.from({ length: middle }, (_, i) => ({ id: 10 + i, position: i + 1, layout: 'STATEMENT', content: { text: `문장 ${i + 1}` } })),
		{ id: 2, position: middle + 1, layout: 'BACK_COVER', content: { message: '뒷표지' } },
	]);
}

// 사진 꽉 n장짜리 덱과 그 이미지 목록(ID → 이미지)
function photoDeck(count) {
	const slides = [
		{ id: 1, position: 0, layout: 'FRONT_COVER', content: { title: '앞표지' } },
		...Array.from({ length: count }, (_, i) => ({ id: 10 + i, position: i + 1, layout: 'FULL_PHOTO', content: { image: { imageId: 100 + i } } })),
		{ id: 2, position: count + 1, layout: 'BACK_COVER', content: { message: '뒷표지' } },
	];
	const images = new Map(Array.from({ length: count }, (_, i) => [100 + i, {
		id: 100 + i,
		status: 'READY',
		width: 1600,
		height: 900,
		dominantColor: '#3a5f7d',
		variants: [{ width: 480, url: `https://img.example.com/${100 + i}/480.webp` }, { width: 1080, url: `https://img.example.com/${100 + i}/1080.webp` }],
	}]));
	return deepFreeze({ slides, images });
}

const imgs = (tree) => elements(tree).filter((node) => node.tag === 'img');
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

// ── 이미지 ──

test('한 장씩 보기는 지금 장의 이미지를 그리고, 다음 두 장의 이미지를 보이지 않게 미리 넣어 둔다', () => {
	const { slides, images } = photoDeck(5);

	const tree = playerView({ slides, images, index: 1, mode: 'single' }, actions);

	const shown = imgs(byClass(tree, 'player__slide')[0]);
	const preload = byClass(tree, 'player__preload')[0];
	assert.deepEqual(shown.map((img) => img.attrs.src), ['https://img.example.com/100/1080.webp']);
	assert.equal(preload.attrs.hidden, true);
	assert.deepEqual(imgs(preload).map((img) => img.attrs.src), ['https://img.example.com/101/1080.webp', 'https://img.example.com/102/1080.webp']);
	// 미리 받는 <img>는 바로 받아야 하므로 lazy가 아니다
	assert.ok(imgs(preload).every((img) => img.attrs.loading === null));
});

test('미리 넣어 둔 이미지는 그 장을 그릴 때와 주소·sizes가 같다(받아 둔 파일을 그대로 쓴다)', () => {
	const { slides, images } = photoDeck(5);

	const [ahead] = imgs(byClass(playerView({ slides, images, index: 1, mode: 'single' }, actions), 'player__preload')[0]);
	const [drawn] = imgs(byClass(playerView({ slides, images, index: 2, mode: 'single' }, actions), 'player__slide')[0]);

	assert.equal(ahead.attrs.srcset, drawn.attrs.srcset);
	assert.equal(ahead.attrs.sizes, drawn.attrs.sizes);
});

test('마지막 장에서는 미리 받을 것이 없다', () => {
	const { slides, images } = photoDeck(2);

	const tree = playerView({ slides, images, index: 3, mode: 'single' }, actions);

	assert.deepEqual(imgs(byClass(tree, 'player__preload')[0]), []);
});

test('스크롤 보기는 가까운 장의 이미지만 바로 받고, 먼 장의 이미지는 가까워질 때 받는다', () => {
	const { slides, images } = photoDeck(200);

	const tree = playerView({ slides, images, index: 100, mode: 'scroll' }, actions);

	const all = imgs(tree);
	assert.equal(all.length, 200);
	assert.equal(all.filter((img) => img.attrs.loading !== 'lazy').length, 3);
	// 모든 이미지에 자리를 잡는 가로세로와 대표 색이 있다
	assert.ok(all.every((img) => img.attrs.width === 1600 && img.attrs.height === 900 && img.attrs.cssVars['--image-color'] === '#3a5f7d'));
});

// ── 출처 표기 ──

function pixabayDeck() {
	const { slides, images } = photoDeck(2);
	const credited = new Map([...images].map(([id, image]) => [id, {
		...image, source: 'PIXABAY', authorName: 'blizniak', authorUrl: 'https://pixabay.com/users/817/', sourceUrl: 'https://pixabay.com/photos/flower-1/',
	}]));
	return deepFreeze({ slides, images: credited });
}

const anchors = (tree) => elements(tree).filter((node) => node.tag === 'a');

test('편집 화면의 재생은 출처 표기를 글자로만 그린다(화면을 누르면 장이 넘어간다)', () => {
	const { slides, images } = pixabayDeck();
	for (const mode of ['single', 'scroll']) {
		const tree = playerView({ slides, images, index: 1, mode }, actions);

		assert.equal(anchors(tree).length, 0, mode);
		assert.ok(byClass(tree, 'slide__credit').length >= 1, mode);
	}
});

test('공유 보기는 출처 표기를 링크로 그린다(한 장씩, 스크롤 모두)', () => {
	const { slides, images } = pixabayDeck();

	const single = playerView({ slides, images, index: 1, mode: 'single', links: true }, actions);
	const scroll = playerView({ slides, images, index: 1, mode: 'scroll', links: true }, actions);

	assert.deepEqual(anchors(single).map((node) => node.attrs.href), ['https://pixabay.com/users/817/', 'https://pixabay.com/photos/flower-1/']);
	assert.equal(anchors(scroll).length, 4);
});

// ── 편집 화면에서 재생을 시작할 장 ──

test('첫 장을 보고 있으면 묻지 않고 처음부터 재생한다', async () => {
	assert.equal(await askStart(0, () => assert.fail('묻지 않는다')), 0);
});

test('다른 장을 보고 있으면 [처음부터]와 [이 장부터]를 묻고, 닫으면 재생하지 않는다', async () => {
	let asked;
	const answer = (value) => async (dialog) => {
		asked = dialog;
		return value;
	};

	assert.equal(await askStart(9, answer('first')), 0);
	assert.equal(await askStart(9, answer('current')), 9);
	for (const closed of ['close', '']) {
		assert.equal(await askStart(9, answer(closed)), null);
	}
	assert.deepEqual(texts(asked.body[0]), ['처음부터', '이 장부터', '10번째 장']);
	assert.deepEqual(byClass(asked.body[0], 'button--primary').flatMap((node) => texts(node)), ['처음부터']);
});
