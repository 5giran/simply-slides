import assert from 'node:assert/strict';
import { test } from 'node:test';

import { inputScale, isBackdropPress, nextCopyStep, onLongPress } from '../../main/resources/static/js/ui.js';

// ── 슬라이드 위의 입력 칸: 글자가 작은 칸은 16px 입력 칸을 줄여 그린다 ──
// iPhone은 글자가 16px보다 작은 입력 칸에 들어가면 화면을 키우고 입력이 끝나도 그대로 둔다.

test('글자가 16px보다 작은 칸은 입력 칸을 (칸의 글자 크기 / 16)으로 줄여 그린다', () => {
	assert.equal(inputScale(8), 0.5);
	assert.equal(inputScale(12), 0.75);
	// 폭 390px 슬라이드의 기본 글자(폭의 3%)
	assert.ok(Math.abs(inputScale(11.7) - 0.73125) < 1e-9);
});

test('줄여 그린 입력 칸의 글자는 칸의 글자와 같은 크기로 보인다', () => {
	for (const fontPx of [7.02, 9.36, 11.7, 15.6]) {
		assert.ok(Math.abs(16 * inputScale(fontPx) - fontPx) < 1e-9, `${fontPx}px`);
	}
});

test('글자가 16px 이상인 칸은 줄이지 않는다', () => {
	assert.equal(inputScale(16), 1);
	assert.equal(inputScale(31.2), 1);
});

test('글자 크기를 읽지 못했으면 줄이지 않는다', () => {
	for (const fontPx of [NaN, 0, -1, undefined]) {
		assert.equal(inputScale(fontPx), 1, String(fontPx));
	}
});

// ── 링크 복사: 결과에 따라 무엇을 보여 줄지 ──
// 복사 결과: 'copied' | 'unavailable'(클립보드가 없음) | 'rejected'(브라우저가 거절) | 'timeout'(답이 없음)
// 공유 창: 'available' | 'unavailable' → 열어 본 뒤에는 'shared' | 'dismissed'(사용자가 닫음) | 'failed'

const NOT_COPIED = ['unavailable', 'rejected', 'timeout'];

test('복사됐으면 알린다(공유 창은 열지 않는다)', () => {
	assert.equal(nextCopyStep('copied', 'available'), 'notify');
	assert.equal(nextCopyStep('copied', 'unavailable'), 'notify');
});

test('복사하지 못했고 공유 창을 쓸 수 있으면 공유 창을 연다', () => {
	assert.deepEqual(NOT_COPIED.map((copied) => nextCopyStep(copied, 'available')), ['share', 'share', 'share']);
});

test('공유 창이 없으면 링크를 직접 고르는 창을 보여 준다', () => {
	assert.deepEqual(NOT_COPIED.map((copied) => nextCopyStep(copied, 'unavailable')), ['show-link', 'show-link', 'show-link']);
});

test('공유 창을 열다 실패했으면 링크를 직접 고르는 창을 보여 준다', () => {
	assert.equal(nextCopyStep('rejected', 'failed'), 'show-link');
});

test('공유 창이 떴으면(공유했거나 사용자가 닫았으면) 더 띄우지 않는다', () => {
	assert.equal(nextCopyStep('unavailable', 'shared'), 'done');
	assert.equal(nextCopyStep('unavailable', 'dismissed'), 'done');
});

test('어느 경우에도 "아무 반응 없음"이 없다: 끝나는 것은 공유 창이 뜬 뒤뿐이다', () => {
	for (const copied of ['copied', ...NOT_COPIED]) {
		for (const share of ['available', 'unavailable', 'shared', 'dismissed', 'failed']) {
			const step = nextCopyStep(copied, share);
			assert.ok(['notify', 'share', 'show-link', 'done'].includes(step), `${copied}/${share} → ${step}`);
			if (step === 'done') {
				assert.ok(['shared', 'dismissed'].includes(share), `${copied}/${share}`);
			}
		}
	}
});

// ── 판 바깥을 눌러 닫기(closedby를 모르는 브라우저) ──
// 판은 화면 아래 400~800, 좌우 0~390에 있다고 하자.
const box = { left: 0, right: 390, top: 400, bottom: 800 };

test('어두운 부분(backdrop)을 누르면 바깥이다: 누른 대상이 판 자신이고 자리가 판 밖이다', () => {
	assert.equal(isBackdropPress(true, { x: 200, y: 100 }, box), true);
});

test('판 안의 버튼을 누른 것은 좌표가 어떻게 나오든 바깥이 아니다', () => {
	// 화면이 확대돼 있을 때처럼 좌표가 판 밖으로 나와도, 누른 대상이 판 안의 요소면 닫지 않는다.
	assert.equal(isBackdropPress(false, { x: 200, y: 100 }, box), false);
	assert.equal(isBackdropPress(false, { x: 200, y: 600 }, box), false);
});

test('판의 여백을 누른 것은 바깥이 아니다: 누른 대상은 판 자신이지만 자리가 판 안이다', () => {
	assert.equal(isBackdropPress(true, { x: 10, y: 410 }, box), false);
});

// ── 길게 누르기 ──

// 듣는 함수만 기록하는 가짜 요소. 누른 요소(tile)는 언제나 selector에 맞는다.
function longPress(t) {
	t.mock.timers.enable({ apis: ['setTimeout'] });
	const listeners = {};
	const tile = { disabled: false };
	const container = { addEventListener: (type, listener) => {
		listeners[type] = listener;
	}, contains: () => true };
	const heard = [];
	onLongPress(container, '.tile', (...args) => heard.push(args));
	const fire = (type, overrides = {}) => {
		const event = {
			pointerId: 4, pointerType: 'touch', clientX: 30, clientY: 40, detail: 1, target: { closest: () => tile },
			prevented: false, stopped: false,
			preventDefault() {
				this.prevented = true;
			},
			stopPropagation() {
				this.stopped = true;
			},
			...overrides,
		};
		listeners[type]?.(event);
		return event;
	};
	return { tile, heard, fire, wait: (ms) => t.mock.timers.tick(ms) };
}

test('길게 누르면 누른 자리를 함께 알리고, 뗄 때의 click은 삼킨다', (t) => {
	const { tile, heard, fire, wait } = longPress(t);

	fire('pointerdown');
	fire('pointermove', { clientX: 36, clientY: 44 }); // 10px보다 적게 떨렸다
	wait(499);
	assert.deepEqual(heard, []);
	wait(1);
	assert.deepEqual(heard, [[tile, { pointerId: 4, x: 30, y: 40 }]]);

	fire('pointerup');
	const click = fire('click');
	assert.equal(click.prevented && click.stopped, true);
	assert.equal(fire('click').prevented, false, '다음 click은 그대로 간다');
});

test('짧게 누르거나 10px 넘게 움직이면 길게 누른 것이 아니고, click도 삼키지 않는다', (t) => {
	const { heard, fire, wait } = longPress(t);

	fire('pointerdown');
	wait(300);
	fire('pointerup');
	assert.equal(fire('click').prevented, false);
	fire('pointerdown');
	fire('pointermove', { clientX: 41 });
	wait(1000);

	assert.deepEqual(heard, []);
});

test('마우스 오른쪽 버튼은 이어서 그을 손가락이 없다. 손가락의 길게 누르기 메뉴(contextmenu)가 먼저 와도 그 손가락을 알린다', (t) => {
	const { tile, heard, fire, wait } = longPress(t);

	fire('pointerdown', { pointerType: 'mouse', pointerId: 1 });
	assert.equal(fire('contextmenu').prevented, true);
	assert.deepEqual(heard, [[tile, { pointerId: null, x: 30, y: 40 }]]);

	fire('pointerdown');
	fire('contextmenu');
	wait(500);
	assert.deepEqual(heard.slice(1), [[tile, { pointerId: 4, x: 30, y: 40 }]], '한 번만 알린다');
});
