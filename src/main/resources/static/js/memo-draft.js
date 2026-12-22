// 메모로 시작하기(홈): 직접 쓴 메모를 붙여 넣어 덱 초안을 만드는 창(docs/spec.md "화면").
// 여기에는 창의 글자, 본문(트리), 판단하는 순수 함수만 둔다. 창을 열고 요청을 보내는 일은 home.js가 한다.
// 메모는 입력 칸에만 있다. 이 파일도 home.js도 메모를 브라우저 저장소에 두지 않는다(테스트가 확인한다).

import { ApiError } from './api.js';
import { h } from './dom.js';

/**
 * 메모의 최대 글자 수. 서버의 값(DraftRules.MAX_MEMO_CHARS, docs/acceptance.md 0절)과 같아야 한다.
 * 화면은 남은 글자 수를 보여 주고 넘긴 메모를 보내지 않는 데에만 쓴다. 받을지 말지는 서버가 정한다.
 * 두 값이 어긋나면 서버가 400으로 거절하고, 화면은 숫자가 없는 문장으로 알린다(draftErrorMessage).
 */
export const MAX_MEMO_CHARS = 3000;

/**
 * 화면이 응답을 기다리는 시간. 서버는 요청 하나를 20초 안에 끝낸다(docs/acceptance.md 0절). 오가는 시간을 더해 넉넉히 잡았다.
 * 기다리는 동안 창의 버튼이 모두 꺼져 있어서, 답이 오지 않을 때 창이 그대로 멈춰 있지 않게 한다.
 */
export const DRAFT_WAIT_MS = 30_000;

// 창 안에서 서로를 가리키는 데 쓰는 id(이름표와 입력 칸, 입력 칸과 그 설명). 이 창은 한 번에 하나만 열린다.
export const MEMO_INPUT_ID = 'memo-draft-input';
export const MEMO_NOTICE_ID = 'memo-draft-notice';
export const MEMO_COUNT_ID = 'memo-draft-count';
export const MEMO_STATUS_ID = 'memo-draft-status';

const count = (number) => number.toLocaleString('ko-KR');

/** 창과 버튼의 글자. 안 될 때의 문장은 아래 memoProblem과 draftErrorMessage에 있다. */
export const MEMO_TEXT = {
	open: '메모로 시작하기',
	notice: '초안을 만들 때 이 메모가 외부 AI 서비스(OpenAI)로 전송돼요.',
	label: `직접 쓴 메모 (${count(MAX_MEMO_CHARS)}자까지)`,
	placeholder: '발표할 내용을 적어 둔 메모를 붙여 넣어 주세요. 장으로 나눈 초안을 만들어요.',
	submit: '초안 만들기',
	working: '만드는 중…',
	waiting: '초안을 만들고 있어요. 메모가 길면 조금 더 걸려요.',
	// 앞의 요청이 끝나기 전에 창이 닫혔다가(Esc, 뒤로 가기) 다시 열려 또 눌렀을 때
	busy: '앞에서 보낸 메모로 아직 초안을 만들고 있어요. 조금만 기다려 주세요.',
};

/**
 * 더 쓸 수 있는 글자 수. 넘었으면 음수다.
 * 서버와 같은 방법으로 센다: 입력 칸의 글자를 다듬지 않고 그대로, 문자열 길이로(줄바꿈과 앞뒤 공백도 한 글자).
 * JS의 length와 서버(Java)의 문자열 길이는 같은 단위(UTF-16)라서 그림 글자도 양쪽이 똑같이 센다.
 */
export function remainingChars(memo) {
	return MAX_MEMO_CHARS - memo.length;
}

/** 입력 칸 아래에 보이는 남은 글자 수. */
export function counterText(memo) {
	const remaining = remainingChars(memo);
	return remaining >= 0 ? `${count(remaining)}자 남았어요` : `${count(-remaining)}자 넘었어요`;
}

/**
 * 보내기 전에 화면이 거르는 것: 빈 메모와 너무 긴 메모. 고칠 것을 말하는 문장을 돌려주고, 보낼 수 있으면 null.
 * 걸러진 메모는 서버에 가지 않는다(서버도 같은 메모를 400으로 거절하고 LLM을 부르지 않는다).
 */
export function memoProblem(memo) {
	if (memo.trim() === '') {
		return '메모를 붙여 넣은 뒤에 눌러 주세요.';
	}
	const over = -remainingChars(memo);
	if (over > 0) {
		return `메모가 ${count(MAX_MEMO_CHARS)}자보다 ${count(over)}자 길어요. 줄인 뒤에 다시 눌러 주세요.`;
	}
	return null;
}

const USE_NEW_DECK = '[새 발표자료]로 직접 만들어 주세요.';
const FAILED = `초안을 만들지 못했어요. 잠시 뒤에 다시 누르거나 ${USE_NEW_DECK}`;

// 실패한 이유(docs/api.md "메모 초안"의 code) → 다음에 할 일을 말하는 문장. after는 "10초"나 "잠시".
const DRAFT_MESSAGES = {
	VALIDATION_FAILED: () => '메모가 너무 길거나 비어 있어요. 고친 뒤에 다시 눌러 주세요.',
	RATE_LIMITED: () => `오늘 쓸 수 있는 횟수를 다 썼어요. 내일 다시 쓰거나 ${USE_NEW_DECK}`,
	DRAFT_DAILY_LIMIT: () => `오늘은 메모로 시작하기가 마감됐어요. 내일 다시 쓰거나 ${USE_NEW_DECK}`,
	QUEUE_FULL: (after) => `지금 초안을 만드는 사람이 많아요. ${after} 뒤에 다시 눌러 주세요.`,
	DRAFT_UNAVAILABLE: () => `지금은 메모로 시작하기를 쓸 수 없어요. 잠시 뒤에 다시 누르거나 ${USE_NEW_DECK}`,
	DRAFT_TIMEOUT: (after) => `초안을 만드는 데 너무 오래 걸려 멈췄어요. ${after} 뒤에 다시 눌러 주세요.`,
	DRAFT_INVALID: () => `이 메모로는 초안을 만들지 못했어요. 메모를 고쳐서 다시 누르거나 ${USE_NEW_DECK}`,
};

/**
 * 초안 요청이 실패했을 때 보여 줄 문장. 오류 코드와 상태 번호는 어느 문장에도 넣지 않는다.
 * 공통 문장(api.js errorMessage)을 쓰지 않는다. 같은 code라도 여기서는 할 말이 다르고
 * (RATE_LIMITED는 "잠시 뒤"가 아니라 "내일"이다), 공통 문장은 모르는 오류에 상태 번호를 붙인다.
 */
export function draftErrorMessage(error) {
	if (!(error instanceof ApiError)) {
		return FAILED;
	}
	if (error.status === 0) {
		// 서버에 닿지 못했거나, 화면이 기다리는 시간(DRAFT_WAIT_MS)이 지났다.
		return '응답을 받지 못했어요. 연결을 확인한 뒤에 다시 눌러 주세요.';
	}
	const message = Object.hasOwn(DRAFT_MESSAGES, error.code) ? DRAFT_MESSAGES[error.code] : null;
	return message ? message(error.retryAfter ? `${error.retryAfter}초` : '잠시') : FAILED;
}

/**
 * 창의 본문(트리 배열). 위에서부터 안내 한 줄, 메모 칸, 남은 글자 수, 안 된 이유가 보일 자리.
 * 새 모양을 만들지 않고 앱의 입력 칸과 문장 모양을 쓴다.
 * - 안내는 메모 칸보다 앞에 둔다(붙여 넣기 전에 읽힌다).
 * - 메모 칸에 maxlength를 두지 않는다. 길이에서 멈추면 붙여 넣은 메모의 뒤쪽이 말없이 잘린다.
 *   넘은 글자 수를 보여 주고, 넘긴 채 누르면 보내지 않고 알린다(memoProblem).
 * - 안 된 이유가 보일 자리(role="status")는 비어 있는 채로 처음부터 둔다.
 *   읽기 프로그램은 이미 있던 요소의 글자가 바뀔 때 읽고, 새로 나타난 요소는 놓치기도 한다.
 *
 * @param oninput 메모 칸의 글자가 바뀔 때 불린다(남은 글자 수를 고치는 곳)
 */
export function memoDraftBody({ oninput }) {
	return [
		h('p', { class: 'dialog__text', id: MEMO_NOTICE_ID }, [MEMO_TEXT.notice]),
		h('div', { class: 'field' }, [
			h('label', { class: 'field__label', for: MEMO_INPUT_ID }, [MEMO_TEXT.label]),
			h('textarea', {
				class: 'input memo-draft__input',
				id: MEMO_INPUT_ID,
				name: 'memo',
				rows: '6',
				placeholder: MEMO_TEXT.placeholder,
				autocomplete: 'off',
				autofocus: true,
				'aria-describedby': `${MEMO_COUNT_ID} ${MEMO_NOTICE_ID}`,
				oninput,
			}),
			h('div', {}, [
				h('p', { class: 'field__label', id: MEMO_COUNT_ID }, [counterText('')]),
				h('p', { class: 'memo-draft__status', id: MEMO_STATUS_ID, role: 'status' }, []),
			]),
		]),
	];
}
