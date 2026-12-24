import assert from 'node:assert/strict';
import { test } from 'node:test';

import { ApiError } from '../../main/resources/static/js/api.js';
import { isDeadShareLink, shareLinkChoice } from '../../main/resources/static/js/share-link.js';

// ── 내보내기의 공유 링크 줄 ──
// 공유 토큰 원문은 그것을 만든 응답에만 들어 있다. 서버에는 해시만 있어서, 화면은 이 기기가 기억하는 값만 안다.

test('이 기기가 공유 링크를 기억하면 "공유 링크 복사"를 고른다', () => {
	assert.deepEqual(shareLinkChoice('share-token'), { action: 'copy', label: '공유 링크 복사', note: '읽기 전용' });
});

test('모르면 "공유 링크 새로 만들기"를 고른다', () => {
	for (const unknown of [undefined, null, '']) {
		assert.deepEqual(shareLinkChoice(unknown), { action: 'create', label: '공유 링크 새로 만들기' });
	}
});

// ── 기억한 공유 링크가 살아 있는지 ──
// 다른 기기에서 공유 링크를 새로 만들면 이 기기가 기억한 링크는 끊긴다.

test('기억한 공유 링크를 조회해 404면 끊긴 링크다', () => {
	assert.equal(isDeadShareLink(new ApiError(404, { code: 'NOT_FOUND' })), true);
	// 프레임워크가 만든 404에는 code가 없을 수 있다
	assert.equal(isDeadShareLink(new ApiError(404)), true);
});

test('연결이 끊겼거나 서버가 답하지 못한 것으로는 끊겼다고 보지 않는다', () => {
	for (const status of [0, 429, 500, 502, 503]) {
		assert.equal(isDeadShareLink(new ApiError(status)), false, String(status));
	}
	assert.equal(isDeadShareLink(new TypeError('Failed to fetch')), false);
	assert.equal(isDeadShareLink(undefined), false);
});
