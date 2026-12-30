// 글 다듬기(편집 화면): 한 장의 글을 AI가 줄이거나 두 장으로 나누자고 제안하는 창(docs/spec.md "화면").
// 창의 글자, 판단하는 순수 함수, 본문(트리), 창의 흐름이 여기에 있다. 저장(수정 요청의 줄)은 edit.js가 한다.
// 서버는 제안을 돌려주기만 한다. 받아들이면 평소에 장을 고치고 더할 때와 같은 요청을 보낸다(polishSteps).
// 장의 글과 제안은 창이 열려 있는 동안에만 있다. 브라우저 저장소에 두지 않는다(테스트가 확인한다).

import { ApiError } from './api.js';
import { h, mount } from './dom.js';
import { button, closeDialog, openDialog } from './ui.js';

/**
 * 다듬을 수 있는 글의 길이. 서버의 값(PolishRules, docs/acceptance.md 0절)과 같아야 한다.
 * 화면은 버튼을 보일지 정하고 너무 긴 글을 보내지 않는 데에만 쓴다. 받을지 말지는 서버가 정한다.
 * 두 값이 어긋나면 서버가 400으로 거절하고, 화면은 숫자가 없는 문장으로 알린다(polishErrorMessage).
 */
export const MIN_POLISH_CHARS = 20;
export const MAX_POLISH_CHARS = 500;

/**
 * 화면이 응답을 기다리는 시간. 서버는 요청 하나를 20초 안에 끝낸다(docs/acceptance.md 0절). 오가는 시간을 더해 넉넉히 잡았다.
 * 기다리는 동안 창의 버튼이 모두 꺼져 있어서, 답이 오지 않을 때 창이 그대로 멈춰 있지 않게 한다.
 */
export const POLISH_WAIT_MS = 30_000;

// 글(text)이 강조인 레이아웃. 서버의 PolishRules.LAYOUTS와 같다.
const POLISH_LAYOUTS = new Set(['STATEMENT', 'PHOTO_TEXT']);

/** 창과 버튼의 글자. 안 될 때의 문장은 아래 polishProblem과 polishErrorMessage에 있다. */
export const POLISH_TEXT = {
	open: '글 다듬기',
	notice: '제안을 받을 때 이 장의 글이 외부 AI 서비스(OpenAI)로 전송돼요.',
	about: '글을 줄이거나 두 장으로 나누자고 제안해요. 버튼을 누르기 전에는 아무것도 바뀌지 않아요.',
	current: '지금 글',
	before: '지금',
	shortened: '제안',
	split: '제안 · 두 장으로 나누기',
	first: '첫 장',
	second: '둘째 장',
	cancel: '취소',
	submit: '제안 받기',
	working: '받는 중…',
	waiting: '제안을 만들고 있어요.',
	keep: '그대로 두기',
	acceptShortened: '이 글로 바꾸기',
	acceptSplit: '두 장으로 나누기',
	doneShortened: '글을 바꿨어요.',
	doneSplit: '두 장으로 나눴어요.',
	// 제안을 받은 뒤에 서버에서 다시 읽어 그 장의 글이 달라졌을 때
	stale: '그 사이에 이 장의 글이 바뀌었어요. 다시 [글 다듬기]를 눌러 주세요.',
};

const count = (number) => number.toLocaleString('ko-KR');

/** 이 장에서 다듬는 글. 대상 레이아웃이 아니면 null. */
export function polishableText(slide) {
	if (!slide || !POLISH_LAYOUTS.has(slide.layout)) {
		return null;
	}
	return typeof slide.content?.text === 'string' ? slide.content.text : null;
}

/**
 * 이 장에 [글 다듬기]를 보일까. 한 문장과 사진+글 장에서 글이 20자 이상일 때만 보인다.
 * 줄일 것이 없는 글로 하루 횟수를 쓰지 않게 한다. 글자는 서버와 같은 방법으로 센다(다듬지 않은 문자열 길이).
 * 너무 긴 글에도 보인다. 긴 글을 쓴 사람이 찾는 버튼이라서, 눌렀을 때 왜 안 되는지 말한다(polishProblem).
 */
export function canPolish(slide) {
	const text = polishableText(slide);
	return text !== null && text.length >= MIN_POLISH_CHARS;
}

/** 보내기 전에 화면이 거르는 것: 너무 긴 글. 고칠 것을 말하는 문장을 돌려주고, 보낼 수 있으면 null. */
export function polishProblem(text) {
	const over = text.length - MAX_POLISH_CHARS;
	if (over > 0) {
		return `글이 ${count(MAX_POLISH_CHARS)}자보다 ${count(over)}자 길어요. 직접 줄이거나 여러 장으로 나눈 뒤에 다시 눌러 주세요.`;
	}
	return null;
}

const EDIT_YOURSELF = '글을 직접 고쳐 주세요.';
const FAILED = `제안을 받지 못했어요. 잠시 뒤에 다시 누르거나 ${EDIT_YOURSELF}`;

// 실패한 이유(docs/api.md "글 다듬기"의 code) → 다음에 할 일을 말하는 문장. after는 "10초"나 "잠시".
const POLISH_MESSAGES = {
	VALIDATION_FAILED: () => '이 장의 글은 다듬을 수 없어요. 글이 너무 짧거나 길지 않은지 확인해 주세요.',
	NOT_FOUND: () => '이 장을 찾을 수 없어요. 화면을 새로 고친 뒤에 다시 해 주세요.',
	RATE_LIMITED: () => `오늘 쓸 수 있는 횟수를 다 썼어요. 내일 다시 쓰거나 ${EDIT_YOURSELF}`,
	POLISH_DAILY_LIMIT: () => `오늘은 글 다듬기가 마감됐어요. 내일 다시 쓰거나 ${EDIT_YOURSELF}`,
	QUEUE_FULL: (after) => `지금 AI를 쓰는 사람이 많아요. ${after} 뒤에 다시 눌러 주세요.`,
	POLISH_UNAVAILABLE: () => `지금은 글 다듬기를 쓸 수 없어요. 잠시 뒤에 다시 누르거나 ${EDIT_YOURSELF}`,
	POLISH_TIMEOUT: (after) => `제안을 만드는 데 너무 오래 걸려 멈췄어요. ${after} 뒤에 다시 눌러 주세요.`,
	POLISH_INVALID: () => `이 글로는 제안을 만들지 못했어요. ${EDIT_YOURSELF}`,
};

/**
 * 제안 요청이 실패했을 때 보여 줄 문장. 오류 코드와 상태 번호는 어느 문장에도 넣지 않는다.
 * 공통 문장(api.js errorMessage)을 쓰지 않는다. 같은 code라도 여기서는 할 말이 다르고
 * (RATE_LIMITED는 "잠시 뒤"가 아니라 "내일"이다), 공통 문장은 모르는 오류에 상태 번호를 붙인다.
 */
export function polishErrorMessage(error) {
	if (!(error instanceof ApiError)) {
		return FAILED;
	}
	if (error.status === 0) {
		// 서버에 닿지 못했거나, 화면이 기다리는 시간(POLISH_WAIT_MS)이 지났다.
		return '응답을 받지 못했어요. 연결을 확인한 뒤에 다시 눌러 주세요.';
	}
	const message = Object.hasOwn(POLISH_MESSAGES, error.code) ? POLISH_MESSAGES[error.code] : null;
	return message ? message(error.retryAfter ? `${error.retryAfter}초` : '잠시') : FAILED;
}

/**
 * 제안을 받아들일 때 보낼 요청들. 서버가 준 장(layout, content)을 고치지 않고 그대로 보낸다.
 * - 줄이는 제안(장 1개): 지금 장 수정 하나.
 * - 나누는 제안(장 2개): 새 장 추가가 먼저이고 지금 장 수정이 나중이다. 요청 두 번이 한 묶음(트랜잭션)이 아니라서,
 *   둘째가 실패해도 원문이 남는 순서로 보낸다(원문은 그대로이고 새 장이 하나 더 있을 뿐이다).
 *
 * @param slides 지금 화면의 장들
 * @param suggestion 서버의 응답 { text, slides }
 * @returns [{ kind: 'add', body: { layout, content, position } }, { kind: 'replace', slideId, body: { layout, content } }].
 *   그 장이 없어졌거나 글이 서버가 읽은 글과 달라졌으면 null(제안이 낡았다)
 */
export function polishSteps(slides, slideId, suggestion) {
	const slide = slides.find((candidate) => candidate.id === slideId);
	const [first, second] = suggestion.slides;
	if (!slide || polishableText(slide) !== suggestion.text || first.layout !== slide.layout) {
		return null;
	}
	const steps = [];
	if (second) {
		steps.push({ kind: 'add', body: { layout: second.layout, content: second.content, position: slide.position + 1 } });
	}
	steps.push({ kind: 'replace', slideId, body: { layout: first.layout, content: first.content } });
	return steps;
}

/** 받아들인 뒤의 알림. */
export function polishDoneMessage(suggestion) {
	return suggestion.slides.length > 1 ? POLISH_TEXT.doneSplit : POLISH_TEXT.doneShortened;
}

// 글 한 덩이: 이름표 + 글. 글은 줄바꿈까지 글자 그대로 보인다(HTML로 해석하지 않는다).
function textBlock(label, text, key) {
	return h('div', { class: 'field' }, [
		h('p', { class: 'field__label' }, [label]),
		h('p', { class: 'polish__text', 'data-polish': key }, [text]),
	]);
}

/**
 * 창의 본문(트리). flow = { step: 'ask' | 'waiting' | 'suggested', text, slides, message }.
 * - ask: 보내기 전이다. 안내 두 줄과 지금 글, [취소] [제안 받기]. 안 됐을 때도 이 모양이고 message에 이유가 있다.
 * - waiting: 같은 모양에 버튼이 모두 꺼져 있다.
 * - suggested: 서버가 읽은 글과 제안, [이 글로 바꾸기](두 장이면 [두 장으로 나누기])와 그 아래 [그대로 두기].
 * 안내는 글보다 앞에 둔다(보내기 전에 읽힌다). 알리는 자리(role="status")는 비어 있는 채로 처음부터 둔다.
 * 읽기 프로그램은 이미 있던 요소의 글자가 바뀔 때 읽는다.
 *
 * @param actions { cancel, submit, accept }
 */
export function polishView({ step, text, slides = null, message = null }, actions) {
	if (step === 'suggested') {
		const split = slides.length > 1;
		return h('div', { class: 'dialog__list' }, [
			textBlock(POLISH_TEXT.before, text, 'before'),
			split
				? h('div', { class: 'dialog__list' }, [
					h('p', { class: 'dialog__subtitle' }, [POLISH_TEXT.split]),
					textBlock(POLISH_TEXT.first, slides[0].content.text, 'after'),
					textBlock(POLISH_TEXT.second, slides[1].content.text, 'after'),
				])
				: textBlock(POLISH_TEXT.shortened, slides[0].content.text, 'after'),
			h('p', { class: 'polish__status', role: 'status' }, []),
			// 두 버튼의 글자가 길어서 휴대폰 너비에서는 나란히 두면 줄이 바뀐다. 위아래로 쌓고 받아들이는 버튼을 위에 둔다.
			h('div', { class: 'dialog__actions polish__choices' }, [
				button({
					icon: 'check',
					label: split ? POLISH_TEXT.acceptSplit : POLISH_TEXT.acceptShortened,
					kind: 'primary',
					'data-key': 'accept',
					onclick: actions.accept,
				}),
				button({ icon: 'close', label: POLISH_TEXT.keep, 'data-key': 'keep', onclick: actions.cancel }),
			]),
		]);
	}
	const waiting = step === 'waiting';
	return h('div', { class: 'dialog__list' }, [
		h('p', { class: 'dialog__text' }, [POLISH_TEXT.notice]),
		h('p', { class: 'dialog__text' }, [POLISH_TEXT.about]),
		textBlock(POLISH_TEXT.current, text, 'before'),
		h('p', { class: 'polish__status', role: 'status' }, [waiting ? POLISH_TEXT.waiting : message].filter(Boolean)),
		h('div', { class: 'dialog__actions' }, [
			button({ icon: 'close', label: POLISH_TEXT.cancel, 'data-key': 'cancel', disabled: waiting, onclick: actions.cancel }),
			button({
				icon: 'polish',
				label: waiting ? POLISH_TEXT.working : POLISH_TEXT.submit,
				kind: 'primary',
				'data-key': 'submit',
				disabled: waiting,
				onclick: actions.submit,
			}),
		]),
	]);
}

/**
 * 창을 열고 닫힐 때까지 기다린다. 창을 여는 것만으로는 아무것도 보내지 않는다. [제안 받기]를 눌러야 요청이 나간다.
 * 창은 통째로 다시 그린다(입력 칸이 없어서 다시 그려도 잃는 것이 없다).
 *
 * @param slide 지금 보고 있는 장
 * @param request () => 제안 요청(Promise<{ data: { text, slides } }>). 줄 선 저장이 끝난 뒤에 보내는 일은 부르는 쪽이 한다
 * @param unauthorized 편집 토큰이 맞지 않다는 답(401)을 받았을 때 부른다
 * @returns 받아들인 제안({ text, slides }). 받아들이지 않고 닫았으면 null
 */
export async function openPolishDialog({ slide, request, unauthorized }) {
	const flow = { step: 'ask', text: polishableText(slide) ?? '', slides: null, message: null };
	let closed = false;
	let accepted = null;
	const dialogClosed = openDialog({ title: POLISH_TEXT.open, body: [h('div', { 'data-slide-polish': true })] });
	const host = document.querySelector('dialog [data-slide-polish]');
	dialogClosed.then(() => {
		closed = true;
	});

	const actions = {
		cancel: (event) => closeDialog(event, 'cancel'),
		submit,
		accept: (event) => {
			accepted = { text: flow.text, slides: flow.slides };
			closeDialog(event, 'ok');
		},
	};

	const draw = () => {
		if (closed) {
			return;
		}
		// 다시 그리면 버튼도 새로 만들어진다. 키보드로 쓰는 사람이 자리를 잃지 않게 주된 버튼에 포커스를 준다.
		mount(host, polishView(flow, actions));
		(host.querySelector('[data-key="accept"]') ?? host.querySelector('[data-key="submit"]:not(:disabled)'))?.focus();
	};

	// 요청은 한 번에 하나만 나간다(기다리는 동안 버튼이 꺼져 있고, 여기서도 한 번 더 막는다).
	async function submit() {
		if (flow.step !== 'ask') {
			return;
		}
		const problem = polishProblem(flow.text);
		if (problem) {
			flow.message = problem;
			draw();
			return;
		}
		flow.step = 'waiting';
		flow.message = null;
		draw();
		try {
			const { data } = await request();
			flow.step = 'suggested';
			flow.text = data.text;
			flow.slides = data.slides;
		}
		catch (error) {
			if (error instanceof ApiError && error.status === 401) {
				unauthorized();
			}
			flow.step = 'ask';
			flow.message = polishErrorMessage(error);
		}
		draw();
	}

	draw();
	await dialogClosed;
	return accepted;
}
