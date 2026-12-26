import assert from 'node:assert/strict';
import { test } from 'node:test';

import { stepIndex } from '../../main/resources/static/js/player.js';
import { SWIPE_PX, onSwipe, swipeDirection, zoomedIn } from '../../main/resources/static/js/swipe.js';

// ── 판별: 누른 자리에서 뗀 자리까지의 움직임 → 넘길 방향 ──

test('왼쪽으로 스와이프하면 다음 장, 오른쪽으로 스와이프하면 이전 장이다', () => {
	assert.equal(swipeDirection(-120, 0), 1);
	assert.equal(swipeDirection(120, 0), -1);
	// 조금 비스듬해도 가로로 더 많이 움직였으면 넘기기다
	assert.equal(swipeDirection(-120, 60), 1);
	assert.equal(swipeDirection(120, -60), -1);
});

test('세로로 더 많이 움직인 동작은 넘기기로 보지 않는다', () => {
	assert.equal(swipeDirection(-120, 200), 0);
	assert.equal(swipeDirection(120, -121), 0);
	// 가로와 세로가 같으면 가로가 더 많은 것이 아니다
	assert.equal(swipeDirection(-120, 120), 0);
});

test('가로로 40px 이하로 움직인 것은 넘기기가 아니다(탭은 그 칸을 고친다)', () => {
	assert.equal(SWIPE_PX, 40);
	assert.equal(swipeDirection(0, 0), 0);
	assert.equal(swipeDirection(-8, 3), 0);
	assert.equal(swipeDirection(-40, 0), 0);
	assert.equal(swipeDirection(-41, 0), 1);
	assert.equal(swipeDirection(41, 0), -1);
});

test('첫 장과 마지막 장에서는 스와이프해도 더 넘어가지 않는다', () => {
	const count = 5;
	const toPrevious = swipeDirection(120, 0);
	const toNext = swipeDirection(-120, 0);

	assert.equal(stepIndex(0, toPrevious, count), 0);
	assert.equal(stepIndex(count - 1, toNext, count), count - 1);
	assert.equal(stepIndex(0, toNext, count), 1);
	assert.equal(stepIndex(count - 1, toPrevious, count), count - 2);
});

// ── 듣기: 화면이 보내는 포인터 이벤트 → swipe(방향) ──
// 브라우저 없이, 듣는 함수만 기록하는 가짜 요소에 이벤트 모양의 값을 넣어 본다.

function fakeContainer() {
	const listeners = {};
	return {
		addEventListener: (type, listener) => {
			listeners[type] = listener;
		},
		fire: (type, event) => listeners[type]?.(event),
	};
}

// 슬라이드가 놓인 곳(.stage) 안의 요소와 바깥의 요소
const onStage = { closest: (selector) => (selector === '.stage' ? {} : null) };
const offStage = { closest: () => null };

function pointer(x, y, overrides = {}) {
	return { pointerId: 1, isPrimary: true, pointerType: 'touch', clientX: x, clientY: y, target: onStage, ...overrides };
}

// 듣기를 걸고, 불린 방향을 모은다. editing을 true로 바꾸면 글자를 고치는 중이다.
function listen() {
	const container = fakeContainer();
	const heard = { swipes: [], editing: false, container };
	onSwipe(container, '.stage', { enabled: () => !heard.editing, swipe: (direction) => heard.swipes.push(direction) });
	return heard;
}

test('슬라이드를 손가락으로 왼쪽으로 밀었다 떼면 다음 장, 오른쪽이면 이전 장으로 간다', () => {
	const heard = listen();

	heard.container.fire('pointerdown', pointer(300, 400));
	heard.container.fire('pointerup', pointer(180, 410));
	heard.container.fire('pointerdown', pointer(100, 400));
	heard.container.fire('pointerup', pointer(260, 380));

	assert.deepEqual(heard.swipes, [1, -1]);
});

test('탭(거의 움직이지 않고 뗌)과 세로로 민 것은 넘기지 않는다', () => {
	const heard = listen();

	heard.container.fire('pointerdown', pointer(200, 400));
	heard.container.fire('pointerup', pointer(203, 401));
	heard.container.fire('pointerdown', pointer(200, 400));
	heard.container.fire('pointerup', pointer(140, 600));

	assert.deepEqual(heard.swipes, []);
});

test('글자를 고치는 중에는 스와이프해도 넘어가지 않는다', () => {
	const heard = listen();
	heard.editing = true;

	heard.container.fire('pointerdown', pointer(300, 400));
	heard.container.fire('pointerup', pointer(150, 400));

	assert.deepEqual(heard.swipes, []);
});

test('누를 때 글자를 고치는 중이었으면, 떼기 전에 편집이 끝났어도 넘기지 않는다', () => {
	const heard = listen();
	heard.editing = true;

	heard.container.fire('pointerdown', pointer(300, 400));
	heard.editing = false;
	heard.container.fire('pointerup', pointer(150, 400));

	assert.deepEqual(heard.swipes, []);
});

test('슬라이드가 놓인 곳 밖에서 시작한 밀기는 넘기지 않는다', () => {
	const heard = listen();

	heard.container.fire('pointerdown', pointer(300, 20, { target: offStage }));
	heard.container.fire('pointerup', pointer(150, 20, { target: offStage }));

	assert.deepEqual(heard.swipes, []);
});

test('마우스로 끈 것은 넘기기로 보지 않는다(펜은 손가락과 같다)', () => {
	const heard = listen();

	heard.container.fire('pointerdown', pointer(300, 400, { pointerType: 'mouse' }));
	heard.container.fire('pointerup', pointer(150, 400, { pointerType: 'mouse' }));
	assert.deepEqual(heard.swipes, []);

	heard.container.fire('pointerdown', pointer(300, 400, { pointerType: 'pen' }));
	heard.container.fire('pointerup', pointer(150, 400, { pointerType: 'pen' }));
	assert.deepEqual(heard.swipes, [1]);
});

test('브라우저가 가져간 동작(스크롤, 확대, 뒤로 가기)은 넘기지 않는다', () => {
	const heard = listen();

	heard.container.fire('pointerdown', pointer(300, 400));
	heard.container.fire('pointercancel', pointer(250, 400));
	heard.container.fire('pointerup', pointer(150, 400));

	assert.deepEqual(heard.swipes, []);
});

test('두 손가락으로 한 동작은 넘기지 않는다', () => {
	const heard = listen();

	heard.container.fire('pointerdown', pointer(300, 400));
	heard.container.fire('pointerdown', pointer(100, 400, { pointerId: 2, isPrimary: false }));
	heard.container.fire('pointerup', pointer(150, 400));
	heard.container.fire('pointerup', pointer(60, 400, { pointerId: 2, isPrimary: false }));

	assert.deepEqual(heard.swipes, []);
});

test('다른 손가락이 떼어진 것은 먼저 누른 손가락의 떼기로 보지 않는다', () => {
	const heard = listen();

	heard.container.fire('pointerdown', pointer(300, 400));
	heard.container.fire('pointerup', pointer(100, 400, { pointerId: 7 }));
	assert.deepEqual(heard.swipes, []);

	heard.container.fire('pointerup', pointer(150, 400));
	assert.deepEqual(heard.swipes, [1]);
});

// ── 화면을 확대해 보는 중 ──

test('화면을 확대해 보는 중인지: 두 손가락으로 벌려 배율이 1보다 커졌을 때다', () => {
	assert.equal(zoomedIn({ scale: 1 }), false);
	assert.equal(zoomedIn({ scale: 1.4 }), true);
	assert.equal(zoomedIn({ scale: 5 }), true);
	// 벌렸다 오므린 뒤 배율이 정확히 1로 돌아오지 않아도 확대하지 않은 것으로 본다
	assert.equal(zoomedIn({ scale: 1.004 }), false);
	// 배율을 알려 주지 않는 브라우저에서는 확대하지 않은 것으로 본다
	assert.equal(zoomedIn(undefined), false);
	assert.equal(zoomedIn({}), false);
});

test('화면을 확대해 보는 중에는 넘기지 않는다(enabled가 false)', () => {
	const container = fakeContainer();
	const viewport = { scale: 2 };
	const swipes = [];
	onSwipe(container, '.stage', { enabled: () => !zoomedIn(viewport), swipe: (direction) => swipes.push(direction) });

	container.fire('pointerdown', pointer(300, 400));
	container.fire('pointerup', pointer(120, 400));
	assert.deepEqual(swipes, []);

	viewport.scale = 1;
	container.fire('pointerdown', pointer(300, 400));
	container.fire('pointerup', pointer(120, 400));
	assert.deepEqual(swipes, [1]);
});
