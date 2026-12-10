// PDF 내보내기: 요청 → (서버가 만드는 동안) 상태 조회 → 내려받기.
// 렌더링은 서버의 대기열에서 하나씩 돈다. 화면은 요청하고 나서 작업 하나의 상태를 간격을 두고 묻는다(docs/api.md "PDF").
// 기다리는 시간은 이 파일 위쪽의 상수 한 곳에 있다.

import { ApiError, errorMessage } from './api.js';
import { h } from './dom.js';
import { button, icon } from './ui.js';

// 상태 조회: 처음 10초는 1초마다(보통 몇 초 안에 끝난다), 그 뒤로는 3초마다.
const POLL_FAST_MS = 1000;
const POLL_FAST_UNTIL_MS = 10_000;
const POLL_SLOW_MS = 3000;
// 이만큼 기다려도 끝나지 않으면 조회를 멈춘다. 서버는 한 번에 하나를 60초까지 그리고 5개까지 줄을 세우므로,
// 앞의 5개가 모두 상한까지 걸려도 내 것이 끝나는 시간(6 x 60초)에 여유를 더했다.
// 멈춰도 작업은 서버에서 계속된다. 다시 누르면 같은 작업을 이어서 기다리거나, 끝나 있으면 바로 받는다.
const POLL_GIVE_UP_MS = 7 * 60_000;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

/** 조회를 시작한 지 elapsedMs가 지났을 때, 다음 조회까지 기다릴 시간(ms). 그만 기다릴 때가 되면 null. */
export function pdfPollDelay(elapsedMs) {
	if (elapsedMs >= POLL_GIVE_UP_MS) {
		return null;
	}
	return elapsedMs < POLL_FAST_UNTIL_MS ? POLL_FAST_MS : POLL_SLOW_MS;
}

/**
 * 지금 서버에 저장된 덱으로 PDF를 요청하고, 끝날 때까지 조회한다.
 * 같은 버전의 PDF가 이미 있으면 서버가 바로 READY를 준다(조회하지 않는다).
 *
 * @param api editApi(token)
 * @param options.stopped () => 그만 기다려야 하면 true(대화상자를 닫았거나 화면을 떠났다). 조회 사이마다 확인한다
 * @param options.wait, options.now 기다리는 함수와 시계(테스트에서 바꿔 끼운다)
 * @returns 끝난 작업(READY나 FAILED인 API 응답). 기다리다 멈췄으면 null(작업은 서버에서 계속된다)
 * @throws ApiError 요청이 거절된 경우(409 처리 중인 사진, 503 대기열, 429 횟수, 401)와 더 물어도 소용없는 경우(404, 401).
 *   연결이 잠깐 끊기거나 서버가 바쁜 것은 다음 조회에서 다시 묻는다
 */
export async function makePdf(api, { stopped = () => false, wait = sleep, now = Date.now } = {}) {
	let { data: job } = await api.requestPdf();
	const startedAt = now();
	while (job.status !== 'READY' && job.status !== 'FAILED') {
		const delay = pdfPollDelay(now() - startedAt);
		if (delay === null) {
			return null;
		}
		await wait(delay);
		if (stopped()) {
			return null;
		}
		try {
			({ data: job } = await api.getPdf(job.id));
		}
		catch (error) {
			if (!(error instanceof ApiError) || error.status === 404 || error.status === 401) {
				throw error;
			}
		}
	}
	return job;
}

// 실패 이유(docs/api.md "PDF 실패 이유") → 다음에 할 일을 알 수 있는 문장.
const FAILURE_MESSAGES = {
	DECK_CHANGED: '만드는 동안 발표자료가 바뀌었어요. 다시 만들면 지금 내용으로 만들어요.',
	RENDER_TIMEOUT: '만드는 데 너무 오래 걸려 멈췄어요. 다시 만들어 주세요.',
	QUEUE_FULL: '지금 PDF를 만드는 사람이 많아요. 잠시 뒤에 다시 만들어 주세요.',
};

/** 실패한 작업에 보여 줄 문장. 그 밖의 이유(서버 쪽 문제)는 잠시 뒤에 다시 해 보라고 한다. */
export function pdfFailureMessage(reason) {
	return FAILURE_MESSAGES[reason] ?? 'PDF를 만들지 못했어요. 잠시 뒤에 다시 만들어 주세요.';
}

/** 요청이 거절됐을 때 보여 줄 문장. PDF에서만 다르게 말할 것(사진 처리, 대기열, 횟수)만 여기서 정하고 나머지는 공통 문장을 쓴다. */
export function pdfErrorMessage(error) {
	if (error instanceof ApiError) {
		if (error.code === 'IMAGES_PROCESSING') {
			return '처리 중인 사진이 있어요. 사진 처리가 끝난 뒤에 다시 만들어 주세요.';
		}
		if (error.code === 'QUEUE_FULL') {
			return FAILURE_MESSAGES.QUEUE_FULL;
		}
		if (error.code === 'RATE_LIMITED') {
			const seconds = error.retryAfter;
			return `PDF를 짧은 시간에 여러 번 만들었어요. ${seconds ? `${seconds}초` : '잠시'} 뒤에 다시 만들어 주세요.`;
		}
	}
	return errorMessage(error);
}

/**
 * PDF 대화상자의 본문(트리). flow = { step: 'working' | 'ready' | 'failed', message, downloadUrl }.
 * 새 모양을 만들지 않고 앱의 버튼과 문장만 쓴다: 만드는 중(누를 수 없는 버튼) → 내려받기(링크) / 실패(문장 + 다시 만들기).
 *
 * @param actions { retry, download }. download는 내려받기 링크를 누를 때 불린다(주소가 만료됐는지 확인하는 용도)
 */
export function pdfExportView({ step, message = null, downloadUrl = null }, actions) {
	if (step === 'ready') {
		return h('div', { class: 'dialog__list' }, [
			h('p', { class: 'dialog__text', role: 'status' }, ['PDF가 준비됐어요.']),
			// 저장소의 주소로 바로 받는다. 서버가 파일 이름(덱 제목)을 붙여 두어서 브라우저가 내려받기로 처리한다.
			h('a', { class: 'button button--primary button--wide', href: downloadUrl, 'data-key': 'download', onclick: actions.download }, [
				icon('file'),
				h('span', { class: 'button__label' }, ['PDF 내려받기']),
			]),
		]);
	}
	if (step === 'failed') {
		return h('div', { class: 'dialog__list' }, [
			h('p', { class: 'dialog__text', role: 'status' }, [message]),
			button({ icon: 'refresh', label: '다시 만들기', class: 'button--wide', 'data-key': 'retry', onclick: actions.retry }),
		]);
	}
	return h('div', { class: 'dialog__list' }, [
		h('p', { class: 'dialog__text', role: 'status' }, ['PDF를 만들고 있어요. 장이 많으면 조금 더 걸려요.']),
		button({ icon: 'file', label: '만드는 중…', class: 'button--wide', disabled: true }),
	]);
}
