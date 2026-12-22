import assert from 'node:assert/strict';
import { test } from 'node:test';

import { shouldRestoreZoom } from '../../main/resources/static/js/ui.js';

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
