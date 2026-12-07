// 홈 화면: 이 기기의 덱 목록 + 새 발표자료 만들기.
// 화면마다 상태 객체 하나(state)와 그리기 함수 하나(view)를 둔다. 상태를 바꾼 뒤 render()를 부른다.

import { createDeck, errorMessage } from './api.js';
import { listDecks, rememberDeck } from './deck-store.js';
import { h, mount } from './dom.js';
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
				? h('p', { class: 'empty' }, ['아직 발표자료가 없어요. 아래 버튼으로 바로 만들 수 있어요.'])
				: h('ul', { class: 'deck-list' }, decks.map(deckRow)),
		]),
		h('nav', { class: 'bottombar' }, [
			button({ icon: 'plus', label: '새 발표자료', kind: 'primary', onclick: openNewDeck }),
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
