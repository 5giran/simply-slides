// 홈 화면: 이 기기의 덱 목록 + 덱을 만드는 두 창구([새 발표자료]는 빈 덱에서 직접, [메모로 시작하기]는 메모로 초안을).
// 화면마다 상태 객체 하나(state)와 그리기 함수 하나(view)를 둔다. 상태를 바꾼 뒤 render()를 부른다.

import { createDeck, createDraft, errorMessage } from './api.js';
import { listDecks, rememberDeck } from './deck-store.js';
import { h, mount } from './dom.js';
import { DRAFT_WAIT_MS, MEMO_COUNT_ID, MEMO_INPUT_ID, MEMO_STATUS_ID, MEMO_TEXT, counterText, draftErrorMessage, memoDraftBody, memoProblem } from './memo-draft.js';
import { button, closeDialog, copyLink, icon, openDialog, toast } from './ui.js';

const state = {
	decks: listDecks(), // [{ editToken, shareToken?, title }]
};

const root = document.getElementById('app');

function render() {
	mount(root, view(state));
}

// 편집 링크. 토큰은 # 뒤에 둔다. # 뒤는 브라우저가 서버로 보내지 않는다.
function editLink(editToken) {
	return `${location.origin}/e#${editToken}`;
}

function view({ decks }) {
	return h('div', {}, [
		h('header', { class: 'topbar' }, [h('h1', { class: 'topbar__heading' }, ['Simply Slides'])]),
		h('main', { class: 'page' }, [
			h('p', { class: 'page__lead' }, ['이 기기에서 만들거나 연 발표자료']),
			decks.length === 0
				? h('p', { class: 'empty' }, ['아직 발표자료가 없어요. 아래에서 새로 만들거나 써 둔 메모로 시작할 수 있어요.'])
				: h('ul', { class: 'deck-list' }, decks.map(deckRow)),
		]),
		h('nav', { class: 'bottombar' }, [
			button({ icon: 'plus', label: '새 발표자료', kind: 'primary', onclick: openNewDeck }),
			button({ icon: 'file', label: MEMO_TEXT.open, onclick: openMemoDraft }),
		]),
	]);
}

function deckRow(deck) {
	return h('li', { class: 'deck-row' }, [
		h('a', { class: 'button deck-row__open', href: `/e#${deck.editToken}` }, [
			icon('edit'),
			h('span', { class: 'deck-row__title' }, [deck.title]),
		]),
		button({ icon: 'copy', label: '편집 링크 복사', onclick: () => copyLink(editLink(deck.editToken), '편집 링크') }),
	]);
}

// 덱 제목과 앞표지 제목은 따로다(덱 제목은 목록과 PDF 파일 이름에 쓴다). 앞표지 제목을 비우면 덱 제목을 쓴다.
async function openNewDeck() {
	let form = null;
	const answer = await openDialog({
		title: '새 발표자료',
		body: [
			h('label', { class: 'field' }, [
				h('span', { class: 'field__label' }, ['덱 제목 (목록에 보여요)']),
				h('input', { class: 'input', name: 'title', type: 'text', required: true, maxlength: '200', autocomplete: 'off', autofocus: true, enterkeyhint: 'next' }),
			]),
			h('label', { class: 'field' }, [
				h('span', { class: 'field__label' }, ['앞표지 제목 (비우면 덱 제목과 같게)']),
				h('input', { class: 'input', name: 'coverTitle', type: 'text', autocomplete: 'off', enterkeyhint: 'done' }),
			]),
		],
		actions: [
			{ label: '취소', value: 'cancel', icon: 'close' },
			{ label: '만들기', value: 'ok', icon: 'check', kind: 'primary' },
		],
		onSubmit: (value, dialog) => {
			const title = dialog.querySelector('input[name="title"]').value.trim();
			const coverTitle = dialog.querySelector('input[name="coverTitle"]').value.trim();
			form = { title, coverTitle: coverTitle || title };
			return title !== '';
		},
	});
	if (answer !== 'ok') {
		return;
	}

	try {
		const { data } = await createDeck(form.title, form.coverTitle);
		// 토큰 원문은 이 응답에 한 번만 온다. 이 기기의 목록에 기억해 둔다.
		rememberDeck({ editToken: data.editToken, shareToken: data.shareToken, title: data.deck.title });
		state.decks = listDecks();
		render();
		await showCreated(data.editToken);
	}
	catch (error) {
		toast(errorMessage(error));
	}
}

// ── 메모로 시작하기 ──
// 창 하나에서 메모를 받고, 기다리고, 안 되면 그 자리에서 알린다. 메모는 입력 칸에만 있다(저장하지 않는다).
// 창의 글자와 본문, 문장을 고르는 일은 memo-draft.js에 있다.

// 초안 요청이 나가 있는 동안 true다. 요청은 한 번에 하나만 보낸다.
// 꺼진 버튼이 먼저 막지만, 기다리는 동안 창이 닫혔다가(Esc, 뒤로 가기) 다시 열려도 두 번 나가지 않게 여기서도 막는다.
let drafting = false;

function openMemoDraft() {
	return openDialog({
		title: MEMO_TEXT.open,
		body: memoDraftBody({ oninput: onMemoInput }),
		actions: [
			{ label: '취소', value: 'cancel', icon: 'close' },
			{ label: MEMO_TEXT.submit, value: 'ok', icon: 'check', kind: 'primary' },
		],
		// 눌러도 창을 닫지 않는다(false). 메모를 입력 칸에 둔 채로 기다리고, 덱이 만들어졌을 때만 requestDraft가 닫는다.
		onSubmit: (value, dialog) => {
			requestDraft(dialog);
			return false;
		},
	});
}

// 글자를 칠 때마다 남은 글자 수를 고친다. 앞에서 보여 준 "안 된 이유"는 메모를 고치기 시작하면 걷는다.
function onMemoInput(event) {
	document.getElementById(MEMO_COUNT_ID).textContent = counterText(event.target.value);
	event.target.removeAttribute('aria-invalid');
	if (!drafting) {
		// 기다리는 동안의 "만들고 있어요"는 걷지 않는다.
		showMemoStatus('');
	}
}

// 창 안의 한 줄: 만드는 중이라는 말이나 안 된 이유. 글자는 텍스트로만 넣는다.
function showMemoStatus(message) {
	document.getElementById(MEMO_STATUS_ID).textContent = message;
}

// 기다리는 동안 두 버튼을 끈다. 보낸 요청은 되돌릴 수 없어서(하루 횟수도 이미 셌다) [취소]도 끈다.
function setDrafting(dialog, on) {
	const submit = dialog.querySelector('button[value="ok"]');
	submit.disabled = on;
	submit.querySelector('.button__label').textContent = on ? MEMO_TEXT.working : MEMO_TEXT.submit;
	dialog.querySelector('button[value="cancel"]').disabled = on;
	if (!on) {
		// 꺼지면서 잃은 포커스를 돌려준다(키보드로 바로 다시 누를 수 있게).
		submit.focus();
	}
}

async function requestDraft(dialog) {
	const input = document.getElementById(MEMO_INPUT_ID);
	// 다듬지 않고 그대로 보낸다. 남은 글자 수도 서버도 이 글자 그대로를 센다.
	const memo = input.value;
	const problem = memoProblem(memo);
	if (problem) {
		// 서버에 보내지 않는다. 포커스는 옮기지 않는다(휴대폰에서 메모 칸에 포커스를 주면 키보드가 올라와 이 문장을 가린다).
		showMemoStatus(problem);
		input.setAttribute('aria-invalid', 'true');
		return;
	}
	if (drafting) {
		showMemoStatus(MEMO_TEXT.busy);
		return;
	}

	drafting = true;
	setDrafting(dialog, true);
	showMemoStatus(MEMO_TEXT.waiting);
	let created;
	try {
		({ data: created } = await createDraft(memo, DRAFT_WAIT_MS));
	}
	catch (error) {
		const message = draftErrorMessage(error);
		if (dialog.open) {
			// 메모는 입력 칸에 그대로 있다. 고치거나 다시 누를 수 있다.
			setDrafting(dialog, false);
			showMemoStatus(message);
		}
		else {
			// 기다리는 동안 창이 닫혔다(Esc, 뒤로 가기).
			toast(message);
		}
		return;
	}
	finally {
		drafting = false;
	}

	// 여기서부터는 [새 발표자료]로 만들었을 때와 같다.
	// 토큰 원문은 이 응답에 한 번만 온다. 기다리는 동안 창이 닫혔더라도 이 기기의 목록에 먼저 기억해 둔다.
	rememberDeck({ editToken: created.editToken, shareToken: created.shareToken, title: created.deck.title });
	state.decks = listDecks();
	render();
	dialog.close();
	await showCreated(created.editToken);
}

// 덱을 만든 직후: 편집 링크 안내와 복사.
async function showCreated(editToken) {
	const link = editLink(editToken);
	await openDialog({
		title: '발표자료를 만들었어요',
		body: [
			h('p', { class: 'dialog__text' }, ['이 링크가 있어야 다시 편집할 수 있어요. 이 기기는 링크를 기억하지만, 잃어버리면 되찾을 수 없어요.']),
			h('textarea', { class: 'input input--link', readonly: true, rows: '3', value: link, 'aria-label': '편집 링크' }),
			h('div', { class: 'dialog__list' }, [
				button({ icon: 'copy', label: '편집 링크 복사', onclick: () => copyLink(link, '편집 링크') }),
				button({ icon: 'edit', label: '편집 시작', kind: 'primary', autofocus: true, onclick: (event) => closeDialog(event, 'edit') }),
			]),
		],
	});
	// 대화상자를 어떻게 닫든 방금 만든 덱의 편집 화면으로 간다(들어오자마자 바로 만든다).
	location.href = `/e#${editToken}`;
}

// 처음 열 때와, 편집 화면에서 뒤로 가기로 돌아올 때(그 사이 제목이 바뀌었을 수 있다) 목록을 다시 읽어 그린다.
window.addEventListener('pageshow', () => {
	state.decks = listDecks();
	render();
});
