import assert from 'node:assert/strict';
import { afterEach, test } from 'node:test';

import { ApiError, createDraft, editApi, errorMessage, imageInUseMessage } from '../../main/resources/static/js/api.js';

const realFetch = globalThis.fetch;
afterEach(() => {
	globalThis.fetch = realFetch;
});

// fetch를 가짜로 바꿔, 어떤 요청이 나갔는지 기록하고 정해 둔 응답을 돌려준다.
function fakeFetch(status, { body = null, headers = {} } = {}) {
	const calls = [];
	globalThis.fetch = async (path, options) => {
		calls.push({ path, ...options });
		return {
			ok: status >= 200 && status < 300,
			status,
			headers: { get: (name) => headers[name] ?? null },
			json: async () => body,
		};
	};
	return calls;
}

test('이미지 삭제는 DELETE에 If-Match(덱 버전)를 붙여 보내고, 응답의 새 덱 버전을 돌려준다', async () => {
	const calls = fakeFetch(204, { headers: { ETag: '"4"' } });

	const result = await editApi('edit-token').deleteImage('"3"', 7);

	assert.equal(calls.length, 1);
	assert.equal(calls[0].method, 'DELETE');
	assert.equal(calls[0].path, '/api/deck/images/7');
	assert.deepEqual(calls[0].headers, { Authorization: 'Bearer edit-token', 'If-Match': '"3"' });
	assert.deepEqual(result, { data: null, etag: '"4"' });
});

test('편집 토큰은 주소에 넣지 않는다', async () => {
	const calls = fakeFetch(204, { headers: { ETag: '"4"' } });

	await editApi('edit-token').deleteImage('"3"', 7);

	assert.equal(calls[0].path.includes('edit-token'), false);
});

test('공유 링크 새로 만들기는 편집 토큰을 헤더로만 보내고, 응답의 새 공유 토큰을 돌려준다', async () => {
	const calls = fakeFetch(200, { body: { shareToken: 'new-share-token' } });

	const { data } = await editApi('edit-token').rotateShareToken();

	assert.equal(calls.length, 1);
	assert.equal(calls[0].method, 'POST');
	assert.equal(calls[0].path, '/api/deck/share-token');
	assert.deepEqual(calls[0].headers, { Authorization: 'Bearer edit-token' });
	assert.deepEqual(data, { shareToken: 'new-share-token' });
});

test('슬라이드가 쓰는 사진을 지우려 하면 서버의 409도 화면의 안내와 같은 문장으로 보여 준다', async () => {
	fakeFetch(409, { body: { status: 409, code: 'IMAGE_IN_USE', detail: '슬라이드가 쓰고 있는 이미지입니다.' } });

	const error = await editApi('edit-token').deleteImage('"3"', 7).catch((thrown) => thrown);

	assert.ok(error instanceof ApiError);
	assert.equal(error.code, 'IMAGE_IN_USE');
	assert.equal(errorMessage(error), imageInUseMessage());
	assert.equal(errorMessage(error), '슬라이드에서 쓰는 사진이라 지울 수 없어요. 그 장에서 사진을 빼거나 바꾼 뒤에 지워 주세요.');
});

test('화면이 먼저 알면 어느 장에서 쓰는지 붙여 안내한다', () => {
	assert.equal(imageInUseMessage([3]), '3번째 장에서 쓰는 사진이라 지울 수 없어요. 그 장에서 사진을 빼거나 바꾼 뒤에 지워 주세요.');
	assert.equal(imageInUseMessage([1, 3, 5]), '1번째, 3번째, 5번째 장에서 쓰는 사진이라 지울 수 없어요. 그 장에서 사진을 빼거나 바꾼 뒤에 지워 주세요.');
});

test('처리 중인 사진이 있어 거절되면 코드가 아니라 문장으로 알려 준다', () => {
	const message = errorMessage(new ApiError(409, { code: 'IMAGES_PROCESSING' }));

	assert.match(message, /처리 중인 사진/);
	assert.equal(/[A-Z]{2,}_|409/.test(message), false);
});

// ── 무료 소재 ──

test('소재 검색은 검색어를 주소에 안전하게 담아 보내고, 편집 토큰은 헤더로만 보낸다', async () => {
	const calls = fakeFetch(200, { body: { available: true, photos: [] } });

	const { data } = await editApi('edit-token').searchStockPhotos('노란 꽃&page=9', 2);

	assert.equal(calls[0].method, 'GET');
	assert.equal(calls[0].path, `/api/stock-photos?query=${encodeURIComponent('노란 꽃&page=9')}&page=2`);
	assert.deepEqual(calls[0].headers, { Authorization: 'Bearer edit-token' });
	assert.equal(calls[0].path.includes('edit-token'), false);
	assert.deepEqual(data, { available: true, photos: [] });
});

test('소재 가져오기는 사진 ID만 보낸다(주소와 작가는 서버가 Pixabay에서 받는다)', async () => {
	const calls = fakeFetch(202, { body: { id: 12, status: 'PROCESSING', source: 'PIXABAY' } });

	const { data } = await editApi('edit-token').importStockPhoto(113735);

	assert.equal(calls[0].method, 'POST');
	assert.equal(calls[0].path, '/api/deck/images/pixabay');
	assert.equal(calls[0].body, JSON.stringify({ photoId: 113735 }));
	assert.equal(data.id, 12);
});

test('가져오기가 거절되면 서버가 알려 준 Retry-After(초)를 에러에 담는다', async () => {
	fakeFetch(503, { body: { code: 'STOCK_UNAVAILABLE' }, headers: { 'Retry-After': '10' } });

	await assert.rejects(editApi('edit-token').importStockPhoto(1), (error) => {
		assert.ok(error instanceof ApiError);
		assert.deepEqual([error.status, error.code, error.retryAfter], [503, 'STOCK_UNAVAILABLE', 10]);
		assert.doesNotMatch(errorMessage(error), /STOCK_UNAVAILABLE|503/);
		return true;
	});
});

// ── 메모 초안 ──

test('메모 초안은 POST /api/decks/draft에 메모만 담아 보낸다(덱을 새로 만드는 요청이라 편집 토큰이 없다)', async () => {
	const created = { editToken: 'edit-token', shareToken: 'share-token', deck: { title: '동아리 박람회 회고' } };
	const calls = fakeFetch(201, { body: created, headers: { ETag: '"0"' } });

	const { data } = await createDraft('첫 줄\n둘째 줄', 30_000);

	assert.equal(calls.length, 1);
	assert.equal(calls[0].method, 'POST');
	assert.equal(calls[0].path, '/api/decks/draft');
	assert.deepEqual(calls[0].headers, { 'Content-Type': 'application/json' });
	assert.equal(calls[0].body, JSON.stringify({ memo: '첫 줄\n둘째 줄' }));
	assert.deepEqual(data, created);
});

test('메모 초안이 거절되면 이유(code)와 서버가 알려 준 Retry-After(초)를 에러에 담는다', async () => {
	fakeFetch(503, { body: { code: 'DRAFT_TIMEOUT' }, headers: { 'Retry-After': '10' } });

	await assert.rejects(createDraft('메모', 30_000), (error) => {
		assert.ok(error instanceof ApiError);
		assert.deepEqual([error.status, error.code, error.retryAfter], [503, 'DRAFT_TIMEOUT', 10]);
		return true;
	});
});

test('메모 초안은 기다리는 시간이 지나면 그만 기다리고, 서버에 닿지 못한 것과 같게 알린다', async () => {
	// 답하지 않는 서버. 요청에 붙은 신호가 그만두라고 할 때만 끝난다(진짜 fetch와 같다).
	globalThis.fetch = (path, { signal }) => new Promise((resolve, reject) => {
		const keepAlive = setTimeout(resolve, 5000);
		signal.addEventListener('abort', () => {
			clearTimeout(keepAlive);
			reject(signal.reason);
		});
	});

	await assert.rejects(createDraft('메모', 20), (error) => {
		assert.ok(error instanceof ApiError);
		assert.equal(error.status, 0);
		return true;
	});
});
