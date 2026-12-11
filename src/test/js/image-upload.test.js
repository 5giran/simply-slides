import assert from 'node:assert/strict';
import { afterEach, test } from 'node:test';

import { ApiError } from '../../main/resources/static/js/api.js';
import { failureMessage, pollDelay, retryDelay, targetSize, uploadImage, waitForImage } from '../../main/resources/static/js/image-upload.js';

const queueFull = (retryAfter = 5) => new ApiError(503, { code: 'QUEUE_FULL' }, retryAfter);

// 서버 API를 흉내 낸다. 부른 순서를 calls에 적는다.
function fakeApi({ completeErrors = [], images = [] } = {}) {
	const calls = [];
	return {
		calls,
		createImageUpload: async (contentType, size) => {
			calls.push(['createImageUpload', contentType, size]);
			return { data: { id: 11, uploadUrl: 'http://storage.test/uploads/11?X-Amz-Signature=abc', expiresAt: '2026-12-08T00:05:00Z' } };
		},
		completeImageUpload: async (id) => {
			calls.push(['completeImageUpload', id]);
			const error = completeErrors.shift();
			if (error) {
				throw error;
			}
			return { data: { id, status: 'PROCESSING' } };
		},
		getImage: async (id) => {
			calls.push(['getImage', id]);
			const next = images.shift();
			if (next instanceof Error) {
				throw next;
			}
			return { data: next };
		},
	};
}

// 저장소로 가는 PUT(fetch)을 가로챈다.
const realFetch = globalThis.fetch;
afterEach(() => {
	globalThis.fetch = realFetch;
});

function stubStorage(status = 200) {
	const requests = [];
	globalThis.fetch = async (url, options) => {
		requests.push({ url, ...options });
		return { ok: status >= 200 && status < 300, status };
	};
	return requests;
}

// ── 줄이기 ──

test('긴 변이 2048px보다 크면 비율을 지켜 줄인다', () => {
	assert.deepEqual(targetSize(8000, 6000), { width: 2048, height: 1536, resized: true });
	assert.deepEqual(targetSize(3000, 4000), { width: 1536, height: 2048, resized: true });
	assert.deepEqual(targetSize(20000, 100), { width: 2048, height: 10, resized: true });
});

test('작은 사진은 키우지 않고 그대로 둔다', () => {
	assert.deepEqual(targetSize(2048, 1365), { width: 2048, height: 1365, resized: false });
	assert.deepEqual(targetSize(640, 480), { width: 640, height: 480, resized: false });
});

test('아주 길쭉한 사진도 짧은 변이 0이 되지 않는다', () => {
	assert.equal(targetSize(40000, 3).height, 1);
});

// ── 올리기 ──

test('줄인 파일의 실제 형식과 바이트 수로 주소를 받고, 그 주소에 같은 형식으로 올린 뒤 완료를 알린다', async () => {
	const api = fakeApi();
	const requests = stubStorage();
	const blob = new Blob([new Uint8Array(1234)], { type: 'image/jpeg' });

	const imageId = await uploadImage(api, blob);

	assert.equal(imageId, 11);
	assert.deepEqual(api.calls, [['createImageUpload', 'image/jpeg', 1234], ['completeImageUpload', 11]]);
	assert.equal(requests.length, 1);
	assert.equal(requests[0].url, 'http://storage.test/uploads/11?X-Amz-Signature=abc');
	assert.equal(requests[0].method, 'PUT');
	assert.equal(requests[0].body, blob);
	assert.deepEqual(requests[0].headers, { 'Content-Type': 'image/jpeg' });
});

test('저장소로 가는 요청에는 편집 토큰(Authorization)과 쿠키를 붙이지 않는다', async () => {
	const requests = stubStorage();

	await uploadImage(fakeApi(), new Blob(['x'], { type: 'image/png' }));

	assert.equal(Object.keys(requests[0].headers).some((name) => name.toLowerCase() === 'authorization'), false);
	assert.equal(requests[0].credentials, 'omit');
	assert.equal(requests[0].referrerPolicy, 'no-referrer');
});

test('저장소가 거절하면(크기나 형식이 서명과 다름) 완료를 알리지 않는다', async () => {
	const api = fakeApi();
	stubStorage(403);

	await assert.rejects(uploadImage(api, new Blob(['x'], { type: 'image/png' })), (error) => error.code === 'UPLOAD_REJECTED');
	assert.deepEqual(api.calls.map(([name]) => name), ['createImageUpload']);
});

test('대기열이 차 있으면(503) Retry-After만큼 기다렸다가 완료 알림만 다시 보낸다(다시 올리지 않는다)', async () => {
	const api = fakeApi({ completeErrors: [queueFull(5), queueFull(7)] });
	const requests = stubStorage();
	const waits = [];
	const steps = [];

	const imageId = await uploadImage(api, new Blob(['x'], { type: 'image/jpeg' }), { wait: async (ms) => waits.push(ms), onStep: (step) => steps.push(step) });

	assert.equal(imageId, 11);
	assert.deepEqual(waits, [5000, 7000]);
	assert.deepEqual(api.calls.map(([name]) => name), ['createImageUpload', 'completeImageUpload', 'completeImageUpload', 'completeImageUpload']);
	assert.equal(requests.length, 1);
	assert.deepEqual(steps, ['uploading', 'waiting', 'waiting']);
});

test('대기열이 계속 차 있으면 6번 다시 보낸 뒤 그만둔다', async () => {
	const api = fakeApi({ completeErrors: Array.from({ length: 10 }, () => queueFull()) });
	stubStorage();
	const waits = [];

	await assert.rejects(uploadImage(api, new Blob(['x'], { type: 'image/jpeg' }), { wait: async (ms) => waits.push(ms) }), (error) => error.code === 'QUEUE_FULL');
	assert.equal(waits.length, 6);
	assert.equal(api.calls.filter(([name]) => name === 'completeImageUpload').length, 7);
});

test('다시 보내는 것은 대기열이 찬 경우뿐이다', () => {
	assert.equal(retryDelay(queueFull(5), 0), 5000);
	assert.equal(retryDelay(new ApiError(409, { code: 'UPLOAD_NOT_FOUND' }), 0), null);
	assert.equal(retryDelay(new ApiError(503, {}), 0), null);
	assert.equal(retryDelay(new ApiError(0), 0), null);
	assert.equal(retryDelay(new Error('x'), 0), null);
});

test('Retry-After가 없으면 5초, 너무 길면 30초까지만 기다린다', () => {
	assert.equal(retryDelay(queueFull(null), 0), 5000);
	assert.equal(retryDelay(queueFull(0), 0), 1000);
	assert.equal(retryDelay(queueFull(3600), 0), 30_000);
});

// ── 처리 결과 조회 ──

test('처음 10초는 1초마다, 그 뒤로는 3초마다 묻고, 2분이 지나면 그만 묻는다', () => {
	assert.equal(pollDelay(0), 1000);
	assert.equal(pollDelay(9999), 1000);
	assert.equal(pollDelay(10_000), 3000);
	assert.equal(pollDelay(119_999), 3000);
	assert.equal(pollDelay(120_000), null);
});

// 시계를 손으로 돌린다. 기다린 만큼 시간이 간다.
function fakeClock() {
	let time = 0;
	return { wait: async (ms) => { time += ms; }, now: () => time };
}

test('READY나 FAILED가 될 때까지 조회한다', async () => {
	const api = fakeApi({ images: [{ id: 11, status: 'PROCESSING' }, { id: 11, status: 'PROCESSING' }, { id: 11, status: 'READY', width: 4, height: 3 }] });

	const image = await waitForImage(api, 11, fakeClock());

	assert.equal(image.status, 'READY');
	assert.equal(api.calls.length, 3);
});

test('같은 사진을 다시 올려 합쳐졌으면 응답의 id(먼저 있던 이미지)를 돌려준다', async () => {
	const api = fakeApi({ images: [{ id: 4, status: 'READY' }] });

	const image = await waitForImage(api, 11, fakeClock());

	assert.deepEqual(api.calls, [['getImage', 11]]);
	assert.equal(image.id, 4);
});

test('실패한 이미지는 이유와 함께 돌려준다', async () => {
	const api = fakeApi({ images: [{ id: 11, status: 'FAILED', failureReason: 'UNSUPPORTED_FORMAT' }] });

	assert.equal((await waitForImage(api, 11, fakeClock())).failureReason, 'UNSUPPORTED_FORMAT');
});

test('2분이 지나도 처리 중이면 null을 돌려주고 그만 묻는다', async () => {
	const api = fakeApi({ images: Array.from({ length: 100 }, () => ({ id: 11, status: 'PROCESSING' })) });

	assert.equal(await waitForImage(api, 11, fakeClock()), null);
	// 10초 동안 10번 + 110초 동안 3초마다
	assert.equal(api.calls.length, 10 + Math.ceil(110 / 3));
});

test('조회가 잠깐 실패해도(연결 끊김, 서버 바쁨) 계속 묻는다', async () => {
	const api = fakeApi({ images: [new ApiError(0), new ApiError(503, {}), { id: 11, status: 'READY' }] });

	assert.equal((await waitForImage(api, 11, fakeClock())).status, 'READY');
});

test('404(합쳐진 기록이 사라짐)와 401은 더 묻지 않고 알린다', async () => {
	for (const status of [404, 401]) {
		const api = fakeApi({ images: [new ApiError(status, {})] });

		await assert.rejects(waitForImage(api, 11, fakeClock()), (error) => error.status === status);
		assert.equal(api.calls.length, 1);
	}
});

// ── 실패 이유 ──

test('실패 이유는 코드가 아니라 다음에 할 일을 알 수 있는 문장으로 보여 준다', () => {
	for (const reason of ['PIXEL_LIMIT_EXCEEDED', 'UNSUPPORTED_FORMAT', 'DECODE_FAILED', 'PROCESSING_TIMEOUT', undefined, 'SOMETHING_NEW']) {
		const message = failureMessage(reason);

		assert.match(message, /[가-힣]/);
		assert.doesNotMatch(message, /[A-Z]{2,}_/);
		assert.match(message, /(올려|저장해서) /);
	}
	assert.notEqual(failureMessage('DECODE_FAILED'), failureMessage('UNSUPPORTED_FORMAT'));
});

test('가져온 사진의 내려받기 실패는 올리기와 다른 문장이다(올린 적이 없으니 다시 올리라고 하지 않는다)', () => {
	const message = failureMessage('DOWNLOAD_FAILED');

	assert.match(message, /내려받지 못했어요.*다시 넣어/);
	assert.doesNotMatch(message, /올려|[A-Z]{2,}_/);
});
