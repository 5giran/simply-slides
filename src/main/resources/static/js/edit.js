// 편집 화면(/e#{편집 토큰}).
// 상태 객체 하나(state)와 그리기 함수 하나(view). 상태를 바꾼 뒤 render()를 부르면 화면 전체를 다시 그린다.
// 편집 토큰은 주소의 # 뒤에서 읽어 메모리에만 두고, Authorization 헤더로만 보낸다.

import { ApiError, editApi, errorMessage } from './api.js';
import { applyOrder, insertSlide, moveCells, removeSlide, replaceSlide } from './deck-ops.js';
import { findDeck, forgetDeck, rememberDeck, replaceEditToken } from './deck-store.js';
import { h, mount, toDom } from './dom.js';
import { imageMap } from './image-fit.js';
import {
	LAYOUT_CHOICES, MAX_TEAM_MEMBERS, addAgendaItem, addTeamMember, getField, layoutName, newContent, setField,
} from './slide-content.js';
import { openPlayer } from './player.js';
import { slideTree } from './slide-render.js';
import { button, closeDialog, confirmDialog, copyLink, icon, inputDialog, openDialog, toast } from './ui.js';

const state = {
	token: location.hash.slice(1),
	status: 'loading', // 'loading' | 'ready' | 'invalid-token' | 'failed'
	deck: null, // GET /api/deck 응답: { title, slides: [{ id, position, layout, content }], ... }
	etag: null, // 지금 덱 버전(ETag). 다음 수정 요청의 If-Match로 보낸다
	images: [], // 이 덱의 이미지(GET /api/deck의 images). 처리 결과를 조회해 덱과 따로 갱신한다
	index: 0, // 보고 있는 슬라이드의 순서
	view: 'slide', // 'slide'(한 장 편집) | 'overview'(전체보기)
	movingId: null, // 전체보기에서 옮기려고 고른 슬라이드의 ID. 없으면 null
};

let api = editApi(state.token);
const root = document.getElementById('app');

function render() {
	const scrollY = window.scrollY;
	mount(root, view(state));
	window.scrollTo(0, scrollY);
}

function currentSlide() {
	return state.deck.slides[state.index];
}

// 슬라이드를 그릴 때 그리기 모듈에 넘기는 값. 이미지는 ID로 찾을 수 있게 넘긴다.
function drawing(options = {}) {
	return { images: imageMap(state.images), ...options };
}

// ── 서버와 맞추기 ──

async function load() {
	const { data, etag } = await api.getDeck();
	state.deck = data;
	state.images = data.images ?? [];
	state.etag = etag;
	state.status = 'ready';
	state.index = Math.min(state.index, data.slides.length - 1);
	// 다른 기기에서 받은 편집 링크로 열어도 이 기기의 목록에 기억한다.
	rememberDeck({ editToken: state.token, title: data.title });
}

// 수정 요청은 한 줄로 세워 하나씩 보낸다.
// 수정마다 덱 버전이 오르므로, 앞 요청의 응답(새 버전)을 받기 전에 다음 요청을 보내면 내 요청끼리 412가 난다.
let queue = Promise.resolve();
// 요청이 실패해 서버에서 다시 읽으면 1 오른다. 그 전에 줄 선 요청은 예전 화면을 바탕으로 만든 것이라 버린다.
let generation = 0;

/**
 * 수정 요청 하나를 줄에 세운다.
 *
 * @param request (etag) => api 호출. 차례가 왔을 때의 덱 버전을 받는다
 * @param apply 성공했을 때 응답으로 상태를 고치는 함수(선택)
 * @returns 성공하면 true
 */
function mutate(request, apply) {
	const queuedAt = generation;
	queue = queue.then(async () => {
		if (queuedAt !== generation) {
			return false;
		}
		try {
			const { data, etag } = await request(state.etag);
			state.etag = etag;
			apply?.(data);
			return true;
		}
		catch (error) {
			generation++;
			await recover(error);
			return false;
		}
	});
	return queue;
}

// 수정이 실패했을 때: 화면은 이미 고친 내용을 보여 주고 있으므로, 서버에서 다시 읽어 실제 상태로 되돌리고 이유를 알린다.
// 412(다른 곳에서 먼저 수정됨)도 여기로 온다. 다시 읽은 덱 버전으로 다음 수정을 이어 간다.
async function recover(error) {
	if (error instanceof ApiError && error.status === 401) {
		state.status = 'invalid-token';
		render();
		return;
	}
	try {
		await load();
	}
	catch (loadError) {
		render();
		toast(errorMessage(loadError));
		return;
	}
	render();
	toast(errorMessage(error));
}

// ── 글자 고치기: 슬라이드 위의 칸을 눌러 그 자리에서 고친다 ──

function startEditing(slot) {
	const slideId = currentSlide().id;
	const field = slot.dataset.field;
	const multiline = slot.hasAttribute('data-multiline');
	const original = getField(currentSlide().content, field) ?? '';

	// 입력 칸(textarea)은 값을 글자로만 다룬다. 칸의 글꼴·크기·정렬을 그대로 물려받는다(slide.css .slot-input).
	const input = toDom(h('textarea', {
		class: 'slot-input',
		rows: '1',
		value: original,
		'aria-label': '슬라이드 글자',
		enterkeyhint: multiline ? 'enter' : 'done',
		spellcheck: 'false',
	}));
	let cancelled = false;
	input.addEventListener('keydown', (event) => {
		// 한글을 조합하는 중의 Enter는 글자를 확정하는 키다. 편집을 끝내는 키로 보지 않는다.
		if (event.isComposing) {
			return;
		}
		if (event.key === 'Escape') {
			cancelled = true;
			input.blur();
		}
		else if (event.key === 'Enter' && !multiline) {
			event.preventDefault();
			input.blur();
		}
	});
	input.addEventListener('input', () => fitHeight(input));
	input.addEventListener('blur', () => {
		// 한 줄짜리 칸에 여러 줄을 붙여 넣으면 한 줄로 잇는다.
		const value = multiline ? input.value : input.value.replace(/\s*\n\s*/g, ' ');
		finishEditing(slot, slideId, field, cancelled ? original : value, original);
	}, { once: true });

	slot.classList.remove('is-empty');
	slot.replaceChildren(input);
	fitHeight(input);
	input.focus();
	input.setSelectionRange(input.value.length, input.value.length);
}

// 입력 칸의 높이를 내용에 맞춘다. CSS(field-sizing)가 해 주는 브라우저에서는 아무것도 하지 않는다.
function fitHeight(input) {
	if (CSS.supports('field-sizing', 'content')) {
		return;
	}
	input.style.height = 'auto';
	input.style.height = `${input.scrollHeight}px`;
}

function finishEditing(slot, slideId, field, value, original) {
	// 편집하는 사이 화면이 다시 그려졌으면(다른 곳에서 수정되어 다시 읽은 경우) 이 입력은 버린다.
	if (!slot.isConnected) {
		return;
	}
	let slide = state.deck.slides.find((candidate) => candidate.id === slideId);
	if (value !== original) {
		slide = saveContent(slide, setField(slide.content, field, value));
	}
	// 고친 칸 하나만 다시 그린다. 화면 전체를 다시 그리면, 편집을 끝내게 한 그 탭(다른 칸이나 아래 버튼)의
	// 대상 요소가 사라져서 탭이 무시된다.
	const fresh = toDom(slideTree(slide, drawing({ editable: true })));
	const freshSlot = fresh.querySelector(`[data-field="${field}"]`);
	const sameShape = fresh.querySelectorAll('[data-field]').length === slot.closest('.slide').querySelectorAll('[data-field]').length;
	if (freshSlot && sameShape) {
		slot.replaceWith(freshSlot);
	}
	else {
		// 구성원이나 목차 항목이 빠져 칸 수가 달라졌다.
		render();
	}
}

/** 슬라이드 내용을 통째로 바꿔 저장한다(PUT). 화면 상태는 먼저 고치고, 실패하면 recover가 서버 상태로 되돌린다. */
function saveContent(slide, content) {
	const changed = { ...slide, content };
	state.deck.slides = replaceSlide(state.deck.slides, changed);
	mutate((etag) => api.replaceSlide(etag, slide.id, { layout: slide.layout, content }));
	return changed;
}

// ── 새 장: 레이아웃 고르기 ──

// "무엇을 강조할까요?" 강조 레이아웃 4개 + 구성원·목차. 사용자는 레이아웃만 고르고, 강조할 칸은 레이아웃이 정한다.
async function openLayoutPicker() {
	const choices = (group) => h('div', { class: 'layout-grid' }, LAYOUT_CHOICES.filter((choice) => choice.group === group).map(layoutChoice));
	const answer = await openDialog({
		title: '무엇을 강조할까요?',
		sheet: true,
		body: [
			choices('emphasis'),
			h('h2', { class: 'dialog__subtitle' }, ['강조 없이 구조를 보여 주는 장']),
			choices('structure'),
		],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	const choice = LAYOUT_CHOICES.find((candidate) => candidate.layout === answer);
	if (!choice) {
		return;
	}
	// 필수 칸 하나를 먼저 받는다. 빈 슬라이드는 서버가 거부한다(레이아웃 규칙).
	const text = await inputDialog({ title: choice.name, label: choice.first, okLabel: '만들기', okIcon: 'plus' });
	if (text !== null) {
		await addSlide(choice.layout, newContent(choice.layout, text));
	}
}

// 고르기 화면의 미리보기도 같은 그리기 모듈로 그린다. 사진이 필수인 레이아웃은 이미지 기능이 붙기 전까지 고를 수 없다.
function layoutChoice(choice) {
	return h('button', { type: 'button', class: 'layout-choice', disabled: choice.needsImage, onclick: (event) => closeDialog(event, choice.layout) }, [
		h('span', { class: 'layout-choice__preview', 'aria-hidden': 'true' }, [slideTree({ layout: choice.layout, content: choice.sample })]),
		h('span', { class: 'layout-choice__name' }, [choice.name]),
		choice.needsImage && h('span', { class: 'button__note' }, ['준비 중']),
	]);
}

/** 새 슬라이드를 보고 있는 장 바로 뒤에 넣고 그 장으로 간다. 뒷표지를 보고 있으면 뒷표지 앞에 넣는다. */
async function addSlide(layout, content) {
	const backCoverPosition = state.deck.slides.length - 1;
	const position = Math.min(state.index + 1, backCoverPosition);
	const added = await mutate((etag) => api.addSlide(etag, { layout, content, position }), (slide) => {
		state.deck.slides = insertSlide(state.deck.slides, slide);
		state.index = slide.position;
		state.view = 'slide';
	});
	if (added) {
		render();
	}
}

// ── 구성원·목차에 하나 더하기(슬라이드 위의 + 버튼) ──

async function addMember() {
	const slideId = currentSlide().id;
	// 서버는 7명째를 400(TEAM_MEMBER_LIMIT)으로 거부한다. 화면은 보내기 전에 다음 장에 이어 만들지 묻는다.
	if ((currentSlide().content.members ?? []).length >= MAX_TEAM_MEMBERS) {
		const next = await confirmDialog({
			title: '다음 장에 이어 만들까요?',
			message: `구성원은 한 장에 ${MAX_TEAM_MEMBERS}명까지예요. 바로 뒤에 구성원 페이지를 하나 더 만들어요.`,
			okLabel: '이어 만들기',
			okIcon: 'plus',
		});
		const name = next ? await inputDialog({ title: '다음 장의 첫 구성원', label: '이름', okLabel: '만들기', okIcon: 'plus' }) : null;
		if (name !== null) {
			await addSlide('TEAM', newContent('TEAM', name));
		}
		return;
	}
	const name = await inputDialog({ title: '구성원 추가', label: '이름', okLabel: '추가', okIcon: 'plus' });
	const slide = state.deck.slides.find((candidate) => candidate.id === slideId);
	if (name !== null && slide) {
		saveContent(slide, addTeamMember(slide.content, name) ?? slide.content);
		render();
	}
}

async function addItem() {
	const slideId = currentSlide().id;
	const text = await inputDialog({ title: '목차 항목 추가', label: '항목', okLabel: '추가', okIcon: 'plus' });
	const slide = state.deck.slides.find((candidate) => candidate.id === slideId);
	if (text !== null && slide) {
		saveContent(slide, addAgendaItem(slide.content, text));
		render();
	}
}

// ── 전체보기: 탭 = 이동, 길게 누르기 = 옮기기·삭제 ──

function openOverview() {
	state.view = state.view === 'overview' ? 'slide' : 'overview';
	state.movingId = null;
	render();
	root.querySelector('.thumb.is-current')?.scrollIntoView({ block: 'center' });
}

function goToSlide(slideId) {
	state.index = state.deck.slides.findIndex((slide) => slide.id === slideId);
	state.view = 'slide';
	render();
	window.scrollTo(0, 0);
}

async function openSlideActions(slideId) {
	const slide = state.deck.slides.find((candidate) => candidate.id === slideId);
	if (slide.layout === 'FRONT_COVER' || slide.layout === 'BACK_COVER') {
		toast('앞표지와 뒷표지는 옮기거나 지울 수 없어요.');
		return;
	}
	const answer = await openDialog({
		title: `${slide.position + 1}번째 장 · ${layoutName(slide.layout)}`,
		sheet: true,
		// 길게 누른 손가락을 떼는 순간 바깥을 누른 것으로 보고 닫히지 않게, 이 판은 버튼으로만 닫는다.
		lightDismiss: false,
		body: [
			h('div', { class: 'dialog__list' }, [
				button({ icon: 'move', label: '옮기기', class: 'button--wide', onclick: (event) => closeDialog(event, 'move') }),
				button({ icon: 'trash', label: '삭제', kind: 'danger', class: 'button--wide', onclick: (event) => closeDialog(event, 'delete') }),
			]),
		],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	longPress.fired = false;
	if (answer === 'move') {
		// 옮길 슬라이드를 고른 상태가 된다. 전체보기가 들어갈 자리(빈 칸)를 보여 준다.
		state.movingId = slideId;
		render();
	}
	else if (answer === 'delete') {
		await deleteSlide(slide);
	}
}

async function deleteSlide(slide) {
	const confirmed = await confirmDialog({
		title: `${slide.position + 1}번째 장을 지울까요?`,
		message: '지우면 되돌릴 수 없어요.',
		okLabel: '삭제',
		okIcon: 'trash',
		danger: true,
	});
	if (!confirmed) {
		return;
	}
	await mutate((etag) => api.deleteSlide(etag, slide.id), () => {
		keepCurrentSlide(() => removeSlide(state.deck.slides, slide.id));
	});
	render();
}

function cancelMove() {
	state.movingId = null;
	render();
}

async function moveSlideTo(position) {
	const slideId = state.movingId;
	state.movingId = null;
	const from = state.deck.slides.find((slide) => slide.id === slideId)?.position;
	if (position !== from) {
		// 서버 API는 "이 슬라이드를 N번째 자리로" 하나다. 응답은 덱 전체의 새 순서다.
		await mutate((etag) => api.moveSlide(etag, slideId, position), (order) => {
			keepCurrentSlide(() => applyOrder(state.deck.slides, order));
		});
	}
	render();
}

// 슬라이드 목록을 바꾼 뒤에도 보고 있던 장을 계속 보게 한다. 그 장이 지워졌으면 같은 자리의 장을 본다.
function keepCurrentSlide(change) {
	const currentId = currentSlide().id;
	state.deck.slides = change();
	const index = state.deck.slides.findIndex((slide) => slide.id === currentId);
	state.index = index === -1 ? Math.min(state.index, state.deck.slides.length - 1) : index;
}

// ── 재생: 보고 있는 장부터. 종료하면 재생에서 보던 장으로 돌아온다 ──

function play() {
	// 재생 화면이 화면 전체를 덮는 동안 편집 화면은 숨긴다(뒤에서 스크롤되거나 Tab으로 닿지 않게).
	root.hidden = true;
	openPlayer({
		slides: state.deck.slides,
		images: imageMap(state.images),
		index: state.index,
		fullscreen: true,
		onExit: (index) => {
			state.index = index;
			state.view = 'slide';
			state.movingId = null;
			root.hidden = false;
			render();
		},
	});
}

// ── 덱 제목, 내보내기 ──

async function renameDeck() {
	const title = await inputDialog({ title: '덱 제목', label: '목록에 보이는 제목이에요', value: state.deck.title, maxlength: '200' });
	if (title === null || title === state.deck.title) {
		return;
	}
	state.deck.title = title;
	render();
	mutate((etag) => api.renameDeck(etag, title), () => rememberDeck({ editToken: state.token, title }));
}

function editLink() {
	return `${location.origin}/e#${state.token}`;
}

async function openExport() {
	// 공유 토큰은 덱을 만든 응답에만 들어 있어서, 이 기기에서 만든 덱만 공유 링크를 안다(서버에는 해시만 있다).
	const shareToken = findDeck(state.token)?.shareToken;
	const answer = await openDialog({
		title: '내보내기',
		sheet: true,
		body: [
			h('div', { class: 'dialog__list' }, [
				button({
					icon: 'link',
					label: '공유 링크 복사',
					note: shareToken ? '읽기 전용' : '이 덱을 만든 기기에서만 복사할 수 있어요',
					class: 'button--wide',
					disabled: !shareToken,
					onclick: () => copyLink(`${location.origin}/p/${shareToken}`, '공유 링크'),
				}),
				button({ icon: 'file', label: 'PDF', note: '준비 중', class: 'button--wide', disabled: true }),
				button({ icon: 'copy', label: '편집 링크 복사', class: 'button--wide', onclick: () => copyLink(editLink(), '편집 링크') }),
				button({ icon: 'refresh', label: '편집 링크 새로 만들기', class: 'button--wide', onclick: (event) => closeDialog(event, 'rotate') }),
			]),
		],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	if (answer === 'rotate') {
		await rotateEditLink();
	}
}

// 편집 링크 새로 만들기: 서버가 저장된 해시를 바꾸는 순간 예전 링크는 무효다.
async function rotateEditLink() {
	const confirmed = await confirmDialog({
		title: '편집 링크를 새로 만들까요?',
		message: '지금까지의 편집 링크는 바로 쓸 수 없게 돼요. 링크가 다른 사람에게 알려졌을 때 쓰세요.',
		okLabel: '새로 만들기',
		okIcon: 'refresh',
	});
	if (!confirmed) {
		return;
	}
	await queue; // 보내는 중인 수정이 예전 토큰으로 끝난 뒤에 바꾼다
	try {
		const { data } = await api.rotateEditToken();
		replaceEditToken(state.token, data.editToken);
		state.token = data.editToken;
		api = editApi(state.token);
		// 주소창의 토큰도 바꾼다. 방문 기록에 예전 토큰이 든 줄을 새로 만들지 않는다.
		history.replaceState(null, '', `#${state.token}`);
		await copyLink(editLink(), '새 편집 링크');
	}
	catch (error) {
		await recover(error);
	}
}

// ── 그리기 ──

function view({ status, deck, index, view: screen, movingId }) {
	if (status === 'loading') {
		return notice('불러오는 중이에요.');
	}
	if (status === 'invalid-token') {
		return notice('이 편집 링크는 쓸 수 없어요.', '링크가 새로 만들어졌거나 발표자료가 지워졌어요.', [
			button({ icon: 'home', label: '목록에서 지우고 홈으로', onclick: forgetAndGoHome }),
		]);
	}
	if (status === 'failed') {
		return notice('발표자료를 불러오지 못했어요.', '연결을 확인하고 다시 시도해 주세요.', [
			button({ icon: 'refresh', label: '다시 시도', kind: 'primary', onclick: start }),
		]);
	}

	const slide = deck.slides[index];
	return h('div', {}, [
		h('header', { class: 'topbar' }, [
			h('a', { class: 'button', href: '/' }, [icon('home'), h('span', { class: 'button__label' }, ['홈'])]),
			button({ icon: 'edit', label: deck.title, class: 'topbar__title', title: '덱 제목 고치기', onclick: renameDeck }),
			button({ icon: 'export', label: '내보내기', onclick: openExport }),
		]),
		screen === 'overview'
			? overview(deck, index, movingId)
			: h('main', { class: 'stage' }, [
				h('div', { class: 'stage__slide' }, [slideTree(slide, drawing({ editable: true }))]),
				h('p', { class: 'stage__caption' }, [`${index + 1} / ${deck.slides.length} · ${layoutName(slide.layout)}`]),
			]),
		// 자주 쓰는 기능은 엄지가 닿는 아래에, 숨은 메뉴 없이 글자를 붙여 둔다.
		h('nav', { class: 'bottombar' }, [
			button({ icon: 'grid', label: '전체보기', 'aria-pressed': String(screen === 'overview'), onclick: openOverview }),
			button({ icon: 'plus', label: '새 장', onclick: openLayoutPicker }),
			button({ icon: 'image', label: '이미지', note: '준비 중', disabled: true }),
			button({ icon: 'play', label: '재생', onclick: play }),
		]),
	]);
}

// 전체보기: 2열 격자. 썸네일도 같은 그리기 모듈로 그린다.
// 옮기는 중(movingId가 있음)에는 옮길 슬라이드를 뺀 줄 사이사이에 들어갈 자리(빈 칸)를 보여 준다.
function overview(deck, index, movingId) {
	const moving = movingId !== null;
	const cells = moving ? moveCells(deck.slides, movingId) : deck.slides.map((slide) => ({ slide }));
	return h('main', { class: 'overview' }, [
		h('p', { class: 'overview__hint' }, [
			moving ? '들어갈 자리를 눌러 주세요.' : '누르면 그 장으로 가요. 길게 누르면 옮기거나 지울 수 있어요.',
			moving && button({ icon: 'close', label: '옮기기 취소', onclick: cancelMove }),
		]),
		h('ol', { class: 'overview__grid' }, cells.map((cell) => h('li', {}, [
			cell.slot ? slotCell(cell) : thumbnail(cell.slide, cell.slide.id === deck.slides[index].id, moving),
		]))),
	]);
}

function thumbnail(slide, current, moving) {
	return h('button', {
		type: 'button',
		class: current ? 'thumb is-current' : 'thumb',
		'data-slide-id': String(slide.id),
		'aria-current': current ? 'true' : null,
		'aria-label': `${slide.position + 1}번째 장, ${layoutName(slide.layout)}`,
		disabled: moving, // 옮기는 중에는 빈 칸만 누를 수 있다
	}, [
		h('span', { class: 'thumb__slide', 'aria-hidden': 'true' }, [slideTree(slide, drawing({ slideVw: 50, lazy: true }))]),
		!moving && h('span', { class: 'thumb__number', 'aria-hidden': 'true' }, [String(slide.position + 1)]),
	]);
}

function slotCell(cell) {
	return h('button', { type: 'button', class: 'thumb thumb--slot', 'data-slot': String(cell.position) }, [
		cell.current ? '원래 자리' : '여기로',
	]);
}

function notice(title, message, actions = []) {
	return h('main', { class: 'notice' }, [
		h('h1', { class: 'dialog__title' }, [title]),
		message && h('p', { class: 'dialog__text' }, [message]),
		...actions,
	]);
}

function forgetAndGoHome() {
	forgetDeck(state.token);
	location.href = '/';
}

// ── 시작 ──

// 화면을 다시 그려도 유지되도록, 슬라이드와 썸네일을 누르는 동작은 바깥(root)에서 한 번만 듣는다.
root.addEventListener('click', (event) => {
	// 슬라이드 위의 글자 칸 → 그 자리에서 고친다
	const slot = event.target.closest('.stage__slide [data-field]');
	if (slot && !slot.querySelector('.slot-input')) {
		startEditing(slot);
		return;
	}
	// 슬라이드 위의 + 버튼
	const action = event.target.closest('.stage__slide [data-action]')?.dataset.action;
	if (action === 'add-member') {
		addMember();
		return;
	}
	if (action === 'add-item') {
		addItem();
		return;
	}
	// 전체보기의 빈 칸 → 고른 슬라이드를 그 자리로
	const target = event.target.closest('.thumb[data-slot]');
	if (target) {
		moveSlideTo(Number(target.dataset.slot));
		return;
	}
	// 전체보기의 썸네일 → 그 장으로 간다. 방금 길게 눌러 메뉴를 연 손가락이 떼어진 것이면 무시한다.
	const thumb = event.target.closest('.thumb[data-slide-id]');
	if (thumb && !longPress.fired) {
		goToSlide(Number(thumb.dataset.slideId));
	}
});

// 길게 누르기: 누른 채 0.5초가 지나면 메뉴를 연다. 그 전에 손가락이 움직이거나(스크롤) 떼어지면 취소한다.
const LONG_PRESS_MS = 500;
const LONG_PRESS_MOVE_PX = 10;
const longPress = { timer: null, x: 0, y: 0, fired: false };

function cancelLongPress() {
	clearTimeout(longPress.timer);
	longPress.timer = null;
}

root.addEventListener('pointerdown', (event) => {
	cancelLongPress();
	longPress.fired = false;
	const thumb = event.target.closest('.thumb[data-slide-id]');
	if (!thumb || thumb.disabled) {
		return;
	}
	longPress.x = event.clientX;
	longPress.y = event.clientY;
	longPress.timer = setTimeout(() => {
		longPress.fired = true;
		openSlideActions(Number(thumb.dataset.slideId));
	}, LONG_PRESS_MS);
});

root.addEventListener('pointermove', (event) => {
	if (longPress.timer && Math.hypot(event.clientX - longPress.x, event.clientY - longPress.y) > LONG_PRESS_MOVE_PX) {
		cancelLongPress();
	}
});

root.addEventListener('pointerup', cancelLongPress);
root.addEventListener('pointercancel', cancelLongPress);

// 길게 누르면 브라우저가 띄우는 메뉴를 막는다. 마우스에서는 오른쪽 버튼이 길게 누르기를 대신한다.
root.addEventListener('contextmenu', (event) => {
	const thumb = event.target.closest('.thumb[data-slide-id]');
	if (!thumb || thumb.disabled) {
		return;
	}
	event.preventDefault();
	cancelLongPress();
	// 길게 누르기 타이머가 먼저 메뉴를 열었으면(터치 기기는 둘 다 일어난다) 또 열지 않는다.
	if (!document.querySelector('dialog[open]')) {
		longPress.fired = true;
		openSlideActions(Number(thumb.dataset.slideId));
	}
});

root.addEventListener('keydown', (event) => {
	if (event.key === 'Enter' && event.target.matches('.stage__slide [data-field]')) {
		event.preventDefault();
		startEditing(event.target);
	}
});

// 주소의 토큰이 바뀌면(다른 편집 링크를 붙여 넣은 경우) 그 덱으로 처음부터 다시 연다.
window.addEventListener('hashchange', () => location.reload());

async function start() {
	if (!state.token) {
		location.replace('/');
		return;
	}
	state.status = 'loading';
	render();
	try {
		await load();
	}
	catch (error) {
		state.status = error instanceof ApiError && error.status === 401 ? 'invalid-token' : 'failed';
	}
	render();
}

start();
