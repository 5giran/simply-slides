import assert from 'node:assert/strict';
import { test } from 'node:test';

import { ApiError } from '../../main/resources/static/js/api.js';
import { makePdf, pdfErrorMessage, pdfExportView, pdfFailureMessage, pdfPollDelay } from '../../main/resources/static/js/pdf-export.js';
import { byClass, elements, texts } from './support.js';

// 서버 API를 흉내 낸다. 부른 순서를 calls에 적는다. jobs는 조회할 때마다 하나씩 꺼내 준다(Error면 던진다).
function fakeApi({ requested, jobs = [] }) {
	const calls = [];
	return {
		calls,
		requestPdf: async () => {
			calls.push(['requestPdf']);
			if (requested instanceof Error) {
				throw requested;
			}
			return { data: requested };
		},
		getPdf: async (id) => {
			calls.push(['getPdf', id]);
			const next = jobs.shift();
			if (next instanceof Error) {
				throw next;
			}
			return { data: next };
		},
	};
}

// 기다리지 않는 시계. 기다린 시간만큼 now가 흐른다.
function fakeClock() {
	const clock = { time: 0, waits: [] };
	clock.wait = async (ms) => {
		clock.waits.push(ms);
		clock.time += ms;
	};
	clock.now = () => clock.time;
	return clock;
}

const ready = { id: 7, status: 'READY', downloadUrl: 'https://storage.test/pdfs/1/3.pdf?X-Amz-Signature=abc', downloadUrlExpiresAt: '2026-12-09T03:05:00Z' };

test('조회 간격: 처음 10초는 1초마다, 그 뒤로는 3초마다, 7분이 지나면 멈춘다', () => {
	assert.equal(pdfPollDelay(0), 1000);
	assert.equal(pdfPollDelay(9_999), 1000);
	assert.equal(pdfPollDelay(10_000), 3000);
	assert.equal(pdfPollDelay(7 * 60_000 - 1), 3000);
	assert.equal(pdfPollDelay(7 * 60_000), null);
});

test('같은 버전의 PDF가 이미 있으면(READY) 조회하지 않고 바로 돌려준다', async () => {
	const api = fakeApi({ requested: ready });
	const clock = fakeClock();

	assert.deepEqual(await makePdf(api, clock), ready);
	assert.deepEqual(api.calls, [['requestPdf']]);
	assert.deepEqual(clock.waits, []);
});

test('READY가 될 때까지 간격을 두고 조회한다', async () => {
	const api = fakeApi({ requested: { id: 7, status: 'QUEUED' }, jobs: [{ id: 7, status: 'QUEUED' }, { id: 7, status: 'RENDERING' }, ready] });
	const clock = fakeClock();

	assert.deepEqual(await makePdf(api, clock), ready);
	assert.deepEqual(api.calls, [['requestPdf'], ['getPdf', 7], ['getPdf', 7], ['getPdf', 7]]);
	assert.deepEqual(clock.waits, [1000, 1000, 1000]);
});

test('FAILED면 이유와 함께 돌려준다', async () => {
	const failed = { id: 7, status: 'FAILED', failureReason: 'DECK_CHANGED' };
	const api = fakeApi({ requested: { id: 7, status: 'QUEUED' }, jobs: [failed] });

	assert.deepEqual(await makePdf(api, fakeClock()), failed);
});

test('요청이 거절되면(409, 503, 429) 조회하지 않고 그 에러를 던진다', async () => {
	for (const error of [new ApiError(409, { code: 'IMAGES_PROCESSING' }), new ApiError(503, { code: 'QUEUE_FULL' }, 10), new ApiError(429, { code: 'RATE_LIMITED' }, 42)]) {
		const api = fakeApi({ requested: error });

		await assert.rejects(makePdf(api, fakeClock()), error);
		assert.deepEqual(api.calls, [['requestPdf']]);
	}
});

test('대화상자를 닫으면(stopped) 다음 조회를 보내지 않고 멈춘다', async () => {
	const api = fakeApi({ requested: { id: 7, status: 'QUEUED' }, jobs: [{ id: 7, status: 'RENDERING' }, ready] });
	let asked = 0;
	// 첫 조회는 하고, 두 번째 조회 전에 닫는다.
	const stopped = () => ++asked > 1;

	assert.equal(await makePdf(api, { ...fakeClock(), stopped }), null);
	assert.deepEqual(api.calls, [['requestPdf'], ['getPdf', 7]]);
});

test('오래 기다려도 끝나지 않으면 멈춘다(작업은 서버에서 계속된다)', async () => {
	const api = fakeApi({ requested: { id: 7, status: 'QUEUED' }, jobs: Array.from({ length: 500 }, () => ({ id: 7, status: 'QUEUED' })) });
	const clock = fakeClock();

	assert.equal(await makePdf(api, clock), null);
	// 7분을 넘긴 첫 조회 차례에서 멈춘다(마지막 간격 3초 안쪽).
	assert.ok(clock.time >= 7 * 60_000 && clock.time < 7 * 60_000 + 3000);
});

test('조회가 잠깐 실패하면(연결 끊김, 서버 오류) 다음 조회에서 다시 묻고, 404와 401은 던진다', async () => {
	const flaky = fakeApi({ requested: { id: 7, status: 'QUEUED' }, jobs: [new ApiError(0), new ApiError(500, { code: 'INTERNAL_ERROR' }), ready] });
	assert.deepEqual(await makePdf(flaky, fakeClock()), ready);

	for (const status of [404, 401]) {
		const gone = fakeApi({ requested: { id: 7, status: 'QUEUED' }, jobs: [new ApiError(status)] });
		await assert.rejects(makePdf(gone, fakeClock()), (error) => error.status === status);
	}
});

test('실패 이유와 거절된 요청을 다음에 할 일을 알 수 있는 문장으로 바꾼다', () => {
	assert.match(pdfFailureMessage('DECK_CHANGED'), /발표자료가 바뀌었어요/);
	assert.match(pdfFailureMessage('RENDER_TIMEOUT'), /오래 걸려/);
	assert.match(pdfFailureMessage('RENDER_FAILED'), /만들지 못했어요/);
	assert.match(pdfFailureMessage('INTERRUPTED'), /만들지 못했어요/);

	assert.match(pdfErrorMessage(new ApiError(409, { code: 'IMAGES_PROCESSING' })), /처리 중인 사진/);
	// 대기열 안내는 사진이 아니라 PDF를 말한다(공통 문장은 사진 올리기용이다).
	assert.match(pdfErrorMessage(new ApiError(503, { code: 'QUEUE_FULL' }, 10)), /PDF를 만드는 사람이 많아요/);
	assert.match(pdfErrorMessage(new ApiError(429, { code: 'RATE_LIMITED' }, 42)), /42초 뒤에/);
	assert.match(pdfErrorMessage(new ApiError(429, { code: 'RATE_LIMITED' })), /잠시 뒤에/);
	assert.match(pdfErrorMessage(new ApiError(0)), /연결/);
});

test('만드는 중에는 누를 수 없는 버튼을, 준비되면 내려받기 링크를, 실패하면 이유와 다시 만들기를 보여 준다', () => {
	const actions = { retry: () => {}, download: () => {} };

	const working = pdfExportView({ step: 'working' }, actions);
	assert.equal(byClass(working, 'button').length, 1);
	assert.equal(byClass(working, 'button')[0].attrs.disabled, true);

	const done = pdfExportView({ step: 'ready', downloadUrl: ready.downloadUrl }, actions);
	const link = elements(done).find((node) => node.tag === 'a');
	assert.equal(link.attrs.href, ready.downloadUrl);
	assert.equal(link.attrs.onclick, actions.download);
	assert.ok(texts(link).includes('PDF 내려받기'));

	const failed = pdfExportView({ step: 'failed', message: pdfFailureMessage('DECK_CHANGED') }, actions);
	assert.ok(texts(failed).some((text) => text.includes('발표자료가 바뀌었어요')));
	assert.equal(byClass(failed, 'button')[0].attrs.onclick, actions.retry);
	assert.ok(texts(failed).includes('다시 만들기'));
});

test('버튼은 모두 아이콘과 글자를 함께 쓴다', () => {
	for (const flow of [{ step: 'working' }, { step: 'ready', downloadUrl: ready.downloadUrl }, { step: 'failed', message: '실패' }]) {
		for (const control of byClass(pdfExportView(flow, { retry: () => {}, download: () => {} }), 'button')) {
			assert.equal(byClass(control, 'icon').length, 1);
			assert.equal(byClass(control, 'button__label').length, 1);
		}
	}
});
