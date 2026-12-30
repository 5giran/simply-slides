import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { afterEach, test } from 'node:test';

import { ApiError, editApi } from '../../main/resources/static/js/api.js';
import {
	MAX_POLISH_CHARS,
	MIN_POLISH_CHARS,
	POLISH_TEXT,
	POLISH_WAIT_MS,
	canPolish,
	polishDoneMessage,
	polishErrorMessage,
	polishProblem,
	polishSteps,
	polishView,
	polishableText,
} from '../../main/resources/static/js/slide-polish.js';
import { deepFreeze, elements, texts } from './support.js';

const STATIC_DIR = new URL('../../main/resources/static/', import.meta.url);
const read = (path) => readFileSync(new URL(path, STATIC_DIR), 'utf8');

const TEXT = '3분기 매출은 작년 같은 분기보다 42% 늘었고 해지율은 절반으로 줄었습니다';
const statement = (text, extra = {}) => ({ id: 11, position: 1, layout: 'STATEMENT', content: { text }, ...extra });

const noop = () => {};
const actions = { cancel: noop, submit: noop, accept: noop };
const byKey = (tree, key) => elements(tree).find((node) => node.attrs['data-key'] === key);
const status = (tree) => elements(tree).find((node) => node.attrs.role === 'status');

const realFetch = globalThis.fetch;
afterEach(() => {
	globalThis.fetch = realFetch;
});

// ── 버튼을 보일까 ──

test('[글 다듬기]는 한 문장과 사진+글 장에서 글이 20자 이상일 때만 보인다', () => {
	assert.equal(MIN_POLISH_CHARS, 20);
	assert.equal(canPolish(statement('가'.repeat(20))), true);
	assert.equal(canPolish(statement('가'.repeat(19))), false);
	assert.equal(canPolish({ id: 1, layout: 'PHOTO_TEXT', content: { image: { imageId: 3 }, text: TEXT } }), true);

	// 다른 레이아웃은 글이 길어도 보이지 않는다.
	assert.equal(canPolish({ id: 1, layout: 'BIG_NUMBER', content: { number: '42%', description: TEXT } }), false);
	assert.equal(canPolish({ id: 1, layout: 'AGENDA', content: { items: [TEXT] } }), false);
	assert.equal(canPolish({ id: 1, layout: 'FULL_PHOTO', content: { image: { imageId: 3 }, caption: TEXT } }), false);
	assert.equal(canPolish({ id: 1, layout: 'FRONT_COVER', content: { title: TEXT } }), false);
	assert.equal(canPolish({ id: 1, layout: 'TEAM', content: { members: [{ name: TEXT }] } }), false);
	assert.equal(canPolish(undefined), false);
});

test('글자는 서버와 같은 방법으로 센다(다듬지 않은 문자열 길이)', () => {
	// 공백과 줄바꿈도 한 글자다. 서버(PolishTarget)도 저장된 글의 문자열 길이를 본다.
	assert.equal(canPolish(statement(`${'가'.repeat(18)}\n `)), true);
	assert.equal(polishableText(statement(' 글 ')), ' 글 ');
	assert.equal(polishableText({ layout: 'BIG_NUMBER', content: { number: '42%' } }), null);
});

test('500자를 넘는 글에도 버튼은 보이고, 누르면 보내지 않고 몇 자를 줄일지 말한다', () => {
	assert.equal(MAX_POLISH_CHARS, 500);
	assert.equal(canPolish(statement('가'.repeat(820))), true);
	assert.equal(polishProblem('가'.repeat(500)), null);
	assert.equal(polishProblem('가'.repeat(20)), null);
	assert.equal(polishProblem('가'.repeat(820)), '글이 500자보다 320자 길어요. 직접 줄이거나 여러 장으로 나눈 뒤에 다시 눌러 주세요.');
});

// ── 안 될 때의 문장 ──

test('실패한 이유마다 다른 문장을 고르고, 어느 문장에도 오류 코드와 상태 번호가 없다', () => {
	const cases = [
		[new ApiError(400, { code: 'VALIDATION_FAILED' }), '이 장의 글은 다듬을 수 없어요. 글이 너무 짧거나 길지 않은지 확인해 주세요.'],
		[new ApiError(404, { code: 'NOT_FOUND' }), '이 장을 찾을 수 없어요. 화면을 새로 고친 뒤에 다시 해 주세요.'],
		[new ApiError(429, { code: 'RATE_LIMITED' }, 3600), '오늘 쓸 수 있는 횟수를 다 썼어요. 내일 다시 쓰거나 글을 직접 고쳐 주세요.'],
		[new ApiError(503, { code: 'POLISH_DAILY_LIMIT' }, 3600), '오늘은 글 다듬기가 마감됐어요. 내일 다시 쓰거나 글을 직접 고쳐 주세요.'],
		[new ApiError(503, { code: 'QUEUE_FULL' }, 10), '지금 AI를 쓰는 사람이 많아요. 10초 뒤에 다시 눌러 주세요.'],
		[new ApiError(503, { code: 'POLISH_UNAVAILABLE' }, 10), '지금은 글 다듬기를 쓸 수 없어요. 잠시 뒤에 다시 누르거나 글을 직접 고쳐 주세요.'],
		[new ApiError(503, { code: 'POLISH_TIMEOUT' }, 10), '제안을 만드는 데 너무 오래 걸려 멈췄어요. 10초 뒤에 다시 눌러 주세요.'],
		[new ApiError(503, { code: 'POLISH_INVALID' }), '이 글로는 제안을 만들지 못했어요. 글을 직접 고쳐 주세요.'],
		[new ApiError(0), '응답을 받지 못했어요. 연결을 확인한 뒤에 다시 눌러 주세요.'],
		[new ApiError(500, { code: 'INTERNAL_ERROR' }), '제안을 받지 못했어요. 잠시 뒤에 다시 누르거나 글을 직접 고쳐 주세요.'],
		[new ApiError(502), '제안을 받지 못했어요. 잠시 뒤에 다시 누르거나 글을 직접 고쳐 주세요.'],
		[new TypeError('화면 쪽 오류'), '제안을 받지 못했어요. 잠시 뒤에 다시 누르거나 글을 직접 고쳐 주세요.'],
	];
	for (const [error, expected] of cases) {
		const message = polishErrorMessage(error);
		assert.equal(message, expected);
		assert.equal(/[A-Z]{2,}_[A-Z]|\b[45]\d\d\b/.test(message), false, `오류 코드나 상태 번호가 보인다: ${message}`);
	}
	// 이유마다 문장이 다르다(같은 문장은 "그 밖" 세 가지뿐이다).
	assert.equal(new Set(cases.map(([error]) => polishErrorMessage(error))).size, cases.length - 2);
});

test('서버가 기다릴 시간을 알려 주지 않으면 "잠시 뒤에"라고 한다', () => {
	assert.equal(polishErrorMessage(new ApiError(503, { code: 'QUEUE_FULL' })), '지금 AI를 쓰는 사람이 많아요. 잠시 뒤에 다시 눌러 주세요.');
	assert.equal(polishErrorMessage(new ApiError(503, { code: 'POLISH_TIMEOUT' })), '제안을 만드는 데 너무 오래 걸려 멈췄어요. 잠시 뒤에 다시 눌러 주세요.');
});

test('메모 초안의 실패 코드는 다듬기의 문장으로 읽지 않는다(코드가 기능마다 따로다)', () => {
	assert.equal(polishErrorMessage(new ApiError(503, { code: 'DRAFT_INVALID' })), '제안을 받지 못했어요. 잠시 뒤에 다시 누르거나 글을 직접 고쳐 주세요.');
});

// ── 창의 본문 ──

test('창에는 보내기 전부터 외부 AI 서비스 안내와 지금 글이 있고, 안내가 글보다 앞에 있다', () => {
	const tree = polishView({ step: 'ask', text: TEXT }, actions);
	const all = texts(tree);

	assert.ok(all.includes('제안을 받을 때 이 장의 글이 외부 AI 서비스(OpenAI)로 전송돼요.'));
	assert.ok(all.includes('글을 줄이거나 두 장으로 나누자고 제안해요. 버튼을 누르기 전에는 아무것도 바뀌지 않아요.'));
	assert.ok(all.includes(TEXT));
	assert.ok(all.indexOf(POLISH_TEXT.notice) < all.indexOf(TEXT));
	assert.deepEqual(texts(byKey(tree, 'cancel')), ['취소']);
	assert.deepEqual(texts(byKey(tree, 'submit')), ['제안 받기']);
	assert.equal(byKey(tree, 'submit').attrs.disabled, false);
});

test('버튼은 창이 넘겨받은 함수를 부른다([제안 받기]를 누르기 전에는 아무것도 보내지 않는다)', () => {
	const handlers = { cancel: () => {}, submit: () => {}, accept: () => {} };
	const ask = polishView({ step: 'ask', text: TEXT }, handlers);
	const suggested = polishView({ step: 'suggested', text: TEXT, slides: [statement('매출 42% 증가')] }, handlers);

	assert.equal(byKey(ask, 'submit').attrs.onclick, handlers.submit);
	assert.equal(byKey(ask, 'cancel').attrs.onclick, handlers.cancel);
	assert.equal(byKey(suggested, 'accept').attrs.onclick, handlers.accept);
	assert.equal(byKey(suggested, 'keep').attrs.onclick, handlers.cancel);
	// 버튼은 폼을 제출하지 않는다(누르면 넘겨받은 함수만 불린다).
	for (const node of elements(ask).concat(elements(suggested)).filter((candidate) => candidate.tag === 'button')) {
		assert.equal(node.attrs.type, 'button');
	}
});

test('기다리는 동안 두 버튼이 모두 꺼지고 "받는 중…"과 만들고 있다는 말이 보인다', () => {
	const tree = polishView({ step: 'waiting', text: TEXT }, actions);

	assert.equal(byKey(tree, 'submit').attrs.disabled, true);
	assert.equal(byKey(tree, 'cancel').attrs.disabled, true);
	assert.deepEqual(texts(byKey(tree, 'submit')), ['받는 중…']);
	assert.deepEqual(texts(status(tree)), ['제안을 만들고 있어요.']);
});

test('알리는 자리는 처음부터 창에 있고 비어 있다가, 안 되면 그 이유가 들어간다', () => {
	const empty = status(polishView({ step: 'ask', text: TEXT }, actions));
	const failed = status(polishView({ step: 'ask', text: TEXT, message: '오늘은 글 다듬기가 마감됐어요.' }, actions));

	assert.equal(empty.attrs.role, 'status');
	assert.deepEqual(empty.children, []);
	assert.deepEqual(texts(failed), ['오늘은 글 다듬기가 마감됐어요.']);
	// 안 된 뒤에도 다시 누를 수 있다.
	assert.equal(byKey(polishView({ step: 'ask', text: TEXT, message: '이유' }, actions), 'submit').attrs.disabled, false);
});

test('줄이는 제안이 오면 지금 글과 제안의 글이 함께 보이고 [그대로 두기] [이 글로 바꾸기]가 있다', () => {
	const tree = polishView({ step: 'suggested', text: TEXT, slides: [statement('3분기 매출 42% 증가')] }, actions);
	const all = texts(tree);

	assert.ok(all.indexOf('지금') < all.indexOf(TEXT));
	assert.ok(all.indexOf(TEXT) < all.indexOf('제안'));
	assert.ok(all.indexOf('제안') < all.indexOf('3분기 매출 42% 증가'));
	assert.deepEqual(texts(byKey(tree, 'keep')), ['그대로 두기']);
	assert.deepEqual(texts(byKey(tree, 'accept')), ['이 글로 바꾸기']);
	assert.equal(byKey(tree, 'accept').attrs.class.split(' ').includes('button--primary'), true);
});

test('제안을 받아들일지 고르는 두 버튼은 위아래로 쌓고, 받아들이는 버튼이 위에 있다(긴 글자가 휴대폰에서 꺾이지 않게)', () => {
	const tree = polishView({ step: 'suggested', text: TEXT, slides: [statement('3분기 매출 42% 증가')] }, actions);
	const row = elements(tree).find((node) => node.attrs.class?.split(' ').includes('polish__choices'));

	assert.deepEqual(row.children.map((node) => node.attrs['data-key']), ['accept', 'keep']);
	assert.match(read('css/app.css'), /\.polish__choices \{\n\tflex-direction: column;\n\}/);
});

test('두 장으로 나누는 제안이 오면 첫 장과 둘째 장의 글이 차례로 보이고 [두 장으로 나누기]가 있다', () => {
	const tree = polishView({
		step: 'suggested',
		text: TEXT,
		slides: [statement('3분기 매출 42% 증가'), { layout: 'STATEMENT', content: { text: '해지율은 절반으로' } }],
	}, actions);
	const all = texts(tree);

	assert.ok(all.includes('제안 · 두 장으로 나누기'));
	assert.ok(all.indexOf('첫 장') < all.indexOf('3분기 매출 42% 증가'));
	assert.ok(all.indexOf('3분기 매출 42% 증가') < all.indexOf('둘째 장'));
	assert.ok(all.indexOf('둘째 장') < all.indexOf('해지율은 절반으로'));
	assert.deepEqual(texts(byKey(tree, 'accept')), ['두 장으로 나누기']);
});

test('지금 글과 제안의 글은 글자 그대로 들어간다(HTML로 해석하지 않는다)', () => {
	const markup = '<img src=x onerror=alert(1)> <b>굵게</b> 쓴 글이 스무 자를 넘습니다';
	const tree = polishView({ step: 'suggested', text: markup, slides: [statement('<script>alert(1)</script>')] }, actions);

	assert.ok(texts(tree).includes(markup));
	assert.ok(texts(tree).includes('<script>alert(1)</script>'));
	assert.equal(elements(tree).some((node) => ['img', 'b', 'script'].includes(node.tag)), false);
});

// ── 받아들이기 ──

test('줄이는 제안을 받아들이면 서버가 준 장 그대로 지금 장 수정 하나를 보낸다', () => {
	const slides = deepFreeze([statement('앞표지', { id: 10, position: 0, layout: 'FRONT_COVER', content: { title: '제목' } }), statement(TEXT)]);
	const suggestion = deepFreeze({ text: TEXT, slides: [{ layout: 'STATEMENT', content: { text: '3분기 매출 42% 증가' } }] });

	assert.deepEqual(polishSteps(slides, 11, suggestion), [
		{ kind: 'replace', slideId: 11, body: { layout: 'STATEMENT', content: { text: '3분기 매출 42% 증가' } } },
	]);
	assert.equal(polishDoneMessage(suggestion), '글을 바꿨어요.');
});

test('나누는 제안은 새 장 추가가 먼저이고 지금 장 수정이 나중이다(둘째가 실패해도 원문이 남는다)', () => {
	const photoText = { id: 11, position: 3, layout: 'PHOTO_TEXT', content: { image: { imageId: 7, crop: { x: 0.1, y: 0, width: 0.5, height: 1 } }, text: TEXT } };
	const suggestion = deepFreeze({
		text: TEXT,
		slides: [
			{ layout: 'PHOTO_TEXT', content: { image: { imageId: 7, crop: { x: 0.1, y: 0, width: 0.5, height: 1 } }, text: '3분기 매출 42% 증가' } },
			{ layout: 'STATEMENT', content: { text: '해지율은 절반으로' } },
		],
	});

	const steps = polishSteps(deepFreeze([photoText]), 11, suggestion);

	assert.deepEqual(steps.map((step) => step.kind), ['add', 'replace']);
	// 새 장은 지금 장 바로 뒤에 들어간다.
	assert.deepEqual(steps[0].body, { layout: 'STATEMENT', content: { text: '해지율은 절반으로' }, position: 4 });
	// 지금 장은 사진(고른 영역 포함)이 그대로이고 글만 바뀐다.
	assert.deepEqual(steps[1], { kind: 'replace', slideId: 11, body: suggestion.slides[0] });
	assert.equal(polishDoneMessage(suggestion), '두 장으로 나눴어요.');
});

test('제안을 받은 뒤에 그 장이 없어졌거나 글이나 레이아웃이 바뀌었으면 적용하지 않는다', () => {
	const suggestion = { text: TEXT, slides: [{ layout: 'STATEMENT', content: { text: '3분기 매출 42% 증가' } }] };

	assert.equal(polishSteps([statement(TEXT, { id: 12 })], 11, suggestion), null);
	assert.equal(polishSteps([statement(`${TEXT} 그리고 더 쓴 글`)], 11, suggestion), null);
	assert.equal(polishSteps([{ id: 11, position: 1, layout: 'PHOTO_TEXT', content: { image: { imageId: 7 }, text: TEXT } }], 11, suggestion), null);
	assert.equal(polishSteps([{ id: 11, position: 1, layout: 'BIG_NUMBER', content: { number: '42%' } }], 11, suggestion), null);
});

// ── 요청 ──

test('제안 요청은 본문 없이 편집 토큰만 붙여 보내고, 덱 버전(If-Match)을 보내지 않는다', async () => {
	const calls = [];
	const suggestion = { text: TEXT, slides: [{ layout: 'STATEMENT', content: { text: '3분기 매출 42% 증가' } }] };
	globalThis.fetch = async (path, options) => {
		calls.push({ path, ...options });
		return { ok: true, status: 200, headers: { get: () => null }, json: async () => suggestion };
	};

	const { data } = await editApi('edit-token').polishSlide(11, POLISH_WAIT_MS);

	assert.equal(calls.length, 1);
	assert.equal(calls[0].method, 'POST');
	assert.equal(calls[0].path, '/api/deck/slides/11/polish');
	assert.deepEqual(calls[0].headers, { Authorization: 'Bearer edit-token' });
	assert.equal(calls[0].body, undefined);
	assert.deepEqual(data, suggestion);
});

test('제안 요청은 기다리는 시간이 지나면 그만 기다리고, 서버에 닿지 못한 것과 같게 알린다', async () => {
	assert.equal(POLISH_WAIT_MS, 30_000);
	// 답하지 않는 서버. 요청에 붙은 신호가 그만두라고 할 때만 끝난다(진짜 fetch와 같다).
	globalThis.fetch = (path, { signal }) => new Promise((resolve, reject) => {
		const keepAlive = setTimeout(resolve, 5000);
		signal.addEventListener('abort', () => {
			clearTimeout(keepAlive);
			reject(signal.reason);
		});
	});

	await assert.rejects(editApi('edit-token').polishSlide(11, 20), (error) => {
		assert.ok(error instanceof ApiError);
		assert.equal(error.status, 0);
		assert.equal(polishErrorMessage(error), '응답을 받지 못했어요. 연결을 확인한 뒤에 다시 눌러 주세요.');
		return true;
	});
});

// ── 범위 밖: 글과 제안을 보관하지 않는다 ──

test('글 다듬기의 화면 코드는 브라우저 저장소를 쓰지 않는다', () => {
	const storage = /\b(localStorage|sessionStorage|indexedDB|document\.cookie|caches)\b/;

	assert.equal(storage.test(read('js/slide-polish.js')), false);
});

test('[글 다듬기]의 아이콘이 아이콘 파일에 있다', () => {
	assert.match(read('icons.svg'), /<symbol id="polish" /);
});
