import assert from 'node:assert/strict';
import { test } from 'node:test';

import { inputScale, isBackdropPress, nextCopyStep } from '../../main/resources/static/js/ui.js';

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
