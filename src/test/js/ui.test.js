import assert from 'node:assert/strict';
import { test } from 'node:test';

import { isBackdropPress, nextCopyStep, shouldRestoreZoom } from '../../main/resources/static/js/ui.js';

// ── 글자 칸을 고치는 동안 커진 화면 되돌리기 ──
// 배율 1이 원래 크기다. iPhone은 글자가 작은 입력 칸에 들어갈 때 화면을 키우고 입력이 끝나도 그대로 둔다.

test('고치기 전에는 원래 크기였는데 입력이 끝났을 때 커져 있으면 되돌린다', () => {
	assert.equal(shouldRestoreZoom(1, 1.33), true);
});

test('고치는 동안 커지지 않았으면 아무것도 하지 않는다 (PC, Android)', () => {
	assert.equal(shouldRestoreZoom(1, 1), false);
});

test('고치기 전에 손으로 키워 둔 화면은 건드리지 않는다', () => {
	assert.equal(shouldRestoreZoom(1.5, 1.5), false);
	assert.equal(shouldRestoreZoom(1.5, 2), false);
});

test('1에서 아주 조금 벗어난 배율은 원래 크기로 본다', () => {
	assert.equal(shouldRestoreZoom(1, 1.004), false);
	assert.equal(shouldRestoreZoom(1.004, 1.33), true);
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
