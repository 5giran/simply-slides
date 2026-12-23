import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

import { ApiError } from '../../main/resources/static/js/api.js';
import {
	MAX_MEMO_CHARS,
	MEMO_COUNT_ID,
	MEMO_INPUT_ID,
	MEMO_NOTICE_ID,
	MEMO_STATUS_ID,
	MEMO_TEXT,
	counterText,
	draftErrorMessage,
	memoDraftBody,
	memoProblem,
	remainingChars,
} from '../../main/resources/static/js/memo-draft.js';
import { elements, texts } from './support.js';

const STATIC_DIR = new URL('../../main/resources/static/', import.meta.url);
const read = (path) => readFileSync(new URL(path, STATIC_DIR), 'utf8');

// 창의 본문은 트리 여러 개다. 한 뿌리 아래에 모아서 훑는다.
function body(handlers = {}) {
	return { tag: 'form', attrs: {}, children: memoDraftBody({ oninput: () => {}, ...handlers }) };
}

const byId = (tree, id) => elements(tree).find((node) => node.attrs.id === id);

// ── 남은 글자 수 ──

test('남은 글자 수는 3,000자에서 쓴 만큼 줄고, 넘으면 넘은 글자 수가 나온다', () => {
	assert.equal(MAX_MEMO_CHARS, 3000);
	assert.equal(remainingChars(''), 3000);
	assert.equal(remainingChars('가'.repeat(520)), 2480);
	assert.equal(remainingChars('가'.repeat(3000)), 0);
	assert.equal(remainingChars('가'.repeat(3320)), -320);

	assert.equal(counterText(''), '3,000자 남았어요');
	assert.equal(counterText('가'.repeat(520)), '2,480자 남았어요');
	assert.equal(counterText('가'.repeat(3000)), '0자 남았어요');
	assert.equal(counterText('가'.repeat(3320)), '320자 넘었어요');
});

test('글자는 서버와 같은 방법으로 센다(줄바꿈과 앞뒤 공백도 한 글자, 서버의 문자열 길이와 같은 단위)', () => {
	assert.equal(remainingChars('첫 줄\n둘째 줄'), 3000 - 8);
	assert.equal(remainingChars('  메모  '), 3000 - 6);
	// 서버(Java 문자열 길이)는 이 그림 글자를 2로 센다. 화면도 같아야 "0자 남았어요"인 메모가 서버에서 거절되지 않는다.
	assert.equal(remainingChars('😀'), 3000 - 2);
});

// ── 보내기 전에 거르는 것 ──

test('빈 메모와 3,000자를 넘는 메모는 보내기 전에 걸러지고, 무엇을 고칠지 문장으로 나온다', () => {
	assert.equal(memoProblem(''), '메모를 붙여 넣은 뒤에 눌러 주세요.');
	assert.equal(memoProblem('  \n\t '), '메모를 붙여 넣은 뒤에 눌러 주세요.');
	assert.equal(memoProblem('가'.repeat(3320)), '메모가 3,000자보다 320자 길어요. 줄인 뒤에 다시 눌러 주세요.');
	assert.equal(memoProblem('가'.repeat(3001)), '메모가 3,000자보다 1자 길어요. 줄인 뒤에 다시 눌러 주세요.');
});

test('1자부터 3,000자까지의 메모는 보낸다', () => {
	assert.equal(memoProblem('가'), null);
	assert.equal(memoProblem('가'.repeat(3000)), null);
	assert.equal(memoProblem('  앞뒤에 공백이 있는 메모\n'), null);
});

// ── 실패했을 때의 문장 ──

const FAILURES = [
	['오늘 횟수를 다 씀', new ApiError(429, { code: 'RATE_LIMITED' }, 43_200), '오늘 쓸 수 있는 횟수를 다 썼어요. 내일 다시 쓰거나 [새 발표자료]로 직접 만들어 주세요.'],
	['오늘은 마감', new ApiError(503, { code: 'DRAFT_DAILY_LIMIT' }, 43_200), '오늘은 메모로 시작하기가 마감됐어요. 내일 다시 쓰거나 [새 발표자료]로 직접 만들어 주세요.'],
	['지금 붐빔', new ApiError(503, { code: 'QUEUE_FULL' }, 10), '지금 초안을 만드는 사람이 많아요. 10초 뒤에 다시 눌러 주세요.'],
	['지금 쓸 수 없음', new ApiError(503, { code: 'DRAFT_UNAVAILABLE' }, 10), '지금은 메모로 시작하기를 쓸 수 없어요. 잠시 뒤에 다시 누르거나 [새 발표자료]로 직접 만들어 주세요.'],
	['시간 초과', new ApiError(503, { code: 'DRAFT_TIMEOUT' }, 10), '초안을 만드는 데 너무 오래 걸려 멈췄어요. 10초 뒤에 다시 눌러 주세요.'],
	['만들지 못함', new ApiError(503, { code: 'DRAFT_INVALID' }), '이 메모로는 초안을 만들지 못했어요. 메모를 고쳐서 다시 누르거나 [새 발표자료]로 직접 만들어 주세요.'],
	['서버가 메모를 받지 않음', new ApiError(400, { code: 'VALIDATION_FAILED', violations: [{ field: 'memo', message: 'TOO_LONG' }] }), '메모가 너무 길거나 비어 있어요. 고친 뒤에 다시 눌러 주세요.'],
	['답이 오지 않음', new ApiError(0), '응답을 받지 못했어요. 연결을 확인한 뒤에 다시 눌러 주세요.'],
	['모르는 코드', new ApiError(500, { code: 'INTERNAL_ERROR' }), '초안을 만들지 못했어요. 잠시 뒤에 다시 누르거나 [새 발표자료]로 직접 만들어 주세요.'],
	['코드가 없는 응답(앞단이 준 504)', new ApiError(504), '초안을 만들지 못했어요. 잠시 뒤에 다시 누르거나 [새 발표자료]로 직접 만들어 주세요.'],
	['화면 코드의 오류', new TypeError('boom'), '초안을 만들지 못했어요. 잠시 뒤에 다시 누르거나 [새 발표자료]로 직접 만들어 주세요.'],
];

test('실패한 이유마다 다음에 할 일을 말하는 문장을 고른다', () => {
	for (const [when, error, message] of FAILURES) {
		assert.equal(draftErrorMessage(error), message, when);
	}
});

test('이유가 다르면 문장도 다르다(횟수, 마감, 붐빔, 쓸 수 없음, 시간 초과, 만들지 못함, 답이 오지 않음)', () => {
	const messages = FAILURES.slice(0, 8).map(([, error]) => draftErrorMessage(error));

	assert.equal(new Set(messages).size, messages.length);
});

test('어느 문장에도 오류 코드와 상태 번호가 없다', () => {
	for (const [when, error] of FAILURES) {
		const message = draftErrorMessage(error);
		assert.equal(/[A-Z]{2,}_|\b[45]\d\d\b|HTTP|boom/.test(message), false, `${when}: ${message}`);
	}
});

test('서버가 기다릴 시간을 알려 주지 않으면 "잠시 뒤에"라고 한다', () => {
	assert.equal(draftErrorMessage(new ApiError(503, { code: 'QUEUE_FULL' })), '지금 초안을 만드는 사람이 많아요. 잠시 뒤에 다시 눌러 주세요.');
	assert.equal(draftErrorMessage(new ApiError(503, { code: 'DRAFT_TIMEOUT' })), '초안을 만드는 데 너무 오래 걸려 멈췄어요. 잠시 뒤에 다시 눌러 주세요.');
});

test('초안 만들기를 쓸 수 없다는 문장은 [새 발표자료]로 직접 만들 수 있음을 알려 준다', () => {
	for (const code of ['RATE_LIMITED', 'DRAFT_DAILY_LIMIT', 'DRAFT_UNAVAILABLE', 'DRAFT_INVALID']) {
		assert.match(draftErrorMessage(new ApiError(503, { code })), /\[새 발표자료\]로 직접 만들어 주세요\.$/, code);
	}
});

// ── 창의 본문 ──

test('창에는 메모가 외부 AI 서비스로 전송된다는 안내 한 줄, 메모 칸, 남은 글자 수가 있다', () => {
	const tree = body();
	const input = byId(tree, MEMO_INPUT_ID);

	assert.ok(texts(tree).includes('초안을 만들 때 이 메모가 외부 AI 서비스(OpenAI)로 전송돼요.'));
	assert.equal(input.tag, 'textarea');
	assert.equal(input.attrs.name, 'memo');
	assert.deepEqual(texts(byId(tree, MEMO_COUNT_ID)), ['3,000자 남았어요']);
});

test('안내는 메모 칸보다 앞에 있다(붙여 넣기 전에 읽힌다)', () => {
	const ids = elements(body()).map((node) => node.attrs.id);

	assert.deepEqual(texts(byId(body(), MEMO_NOTICE_ID)), [MEMO_TEXT.notice]);
	assert.ok(ids.indexOf(MEMO_NOTICE_ID) < ids.indexOf(MEMO_INPUT_ID));
});

test('메모 칸에는 이름표가 붙어 있고, 읽기 프로그램에 남은 글자 수와 안내가 함께 전해진다', () => {
	const tree = body();
	const input = byId(tree, MEMO_INPUT_ID);
	const label = elements(tree).find((node) => node.tag === 'label');

	assert.equal(label.attrs.for, MEMO_INPUT_ID);
	assert.deepEqual(texts(label), ['직접 쓴 메모 (3,000자까지)']);
	for (const id of input.attrs['aria-describedby'].split(' ')) {
		assert.ok(byId(tree, id), `${id}가 창 안에 없다`);
	}
	assert.ok(input.attrs['aria-describedby'].split(' ').includes(MEMO_COUNT_ID));
});

test('메모 칸은 길이에서 멈추지 않는다(붙여 넣은 메모의 뒤쪽이 말없이 잘리지 않는다)', () => {
	const input = byId(body(), MEMO_INPUT_ID);

	assert.equal('maxlength' in input.attrs, false);
});

test('메모 칸에 글자를 넣으면 창이 넘겨받은 함수가 불린다(남은 글자 수를 고치는 곳)', () => {
	const oninput = () => {};

	assert.equal(byId(body({ oninput }), MEMO_INPUT_ID).attrs.oninput, oninput);
});

test('안 된 이유를 보여 줄 자리는 처음부터 창에 있고 비어 있다(읽기 프로그램은 있던 요소의 글자가 바뀔 때 읽는다)', () => {
	const status = byId(body(), MEMO_STATUS_ID);

	assert.equal(status.attrs.role, 'status');
	assert.deepEqual(status.children, []);
	assert.equal('hidden' in status.attrs, false);
});

// iPhone은 글자가 16px보다 작은 입력 칸에 들어갈 때 화면을 확대한다.
// 메모 칸은 앱의 입력 칸 모양(.input)을 그대로 쓰고, 그 모양은 바탕 글자 크기(16px)를 물려받는다.
test('메모 칸의 글자는 16px다(iPhone에서 눌러도 화면이 확대되지 않는 크기)', () => {
	const css = read('css/app.css');
	const rule = (selector) => {
		const start = css.indexOf(`\n${selector} {`);
		assert.notEqual(start, -1, `${selector} 규칙이 없다`);
		return css.slice(start, css.indexOf('}', start));
	};
	const classes = byId(body(), MEMO_INPUT_ID).attrs.class.split(' ');

	assert.ok(classes.includes('input'));
	assert.match(rule('html'), /font-size: 16px;/);
	assert.match(rule('.input'), /font: inherit;/);
	for (const name of classes.filter((className) => className !== 'input')) {
		assert.equal(/font(-size)?:/.test(rule(`.${name}`)), false, `.${name}이 글자 크기를 바꾼다`);
	}
});

// ── 범위 밖: 메모를 보관하지 않는다 ──

test('메모로 시작하기의 화면 코드는 브라우저 저장소를 쓰지 않는다(메모는 창이 열려 있는 동안 입력 칸에만 있다)', () => {
	const storage = /\b(localStorage|sessionStorage|indexedDB|document\.cookie|caches)\b/;

	for (const name of ['js/memo-draft.js', 'js/home.js']) {
		assert.equal(storage.test(read(name)), false, `${name}이 브라우저 저장소를 쓴다`);
	}
});

test('만드는 동안과 버튼의 글자', () => {
	assert.equal(MEMO_TEXT.open, '메모로 시작하기');
	assert.equal(MEMO_TEXT.submit, '초안 만들기');
	assert.equal(MEMO_TEXT.working, '만드는 중…');
	assert.equal(MEMO_TEXT.waiting, '초안을 만들고 있어요. 메모가 길면 조금 더 걸려요.');
});
