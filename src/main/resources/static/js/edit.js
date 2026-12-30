// 편집 화면(/e#{편집 토큰}).
// 상태 객체 하나(state)와 그리기 함수 하나(view). 상태를 바꾼 뒤 render()를 부르면 화면 전체를 다시 그린다.
// 편집 토큰은 주소의 # 뒤에서 읽어 메모리에만 두고, Authorization 헤더로만 보낸다.

import { ApiError, editApi, errorMessage, getSharedDeck, imageInUseMessage } from './api.js';
import { applyOrder, insertSlide, moveCells, photoSlideAfter, positionAfter, removeSlide, replaceSlide } from './deck-ops.js';
import { openThemePicker } from './deck-theme.js';
import { findDeck, forgetDeck, forgetShareToken, rememberDeck, rememberShareToken, replaceEditToken } from './deck-store.js';
import { h, mount, toDom } from './dom.js';
import { emphasisFields, pickedContent, resumePicking, withEmphasis } from './emphasis.js';
import { emphasisPicker, repaintEmphasis } from './emphasis-picker.js';
import { imageMap } from './image-fit.js';
import { onPhotoMove } from './image-move.js';
import { cropTarget, imagePanelView, slidesUsingImage, unusedFailures, upsertImage } from './image-panel.js';
import { ACCEPTED_TYPES, prepareFile, uploadImage, waitForImage } from './image-upload.js';
import { makePdf, pdfErrorMessage, pdfExportView, pdfFailureMessage } from './pdf-export.js';
import {
	LAYOUT_CHOICES, MAX_TEAM_MEMBERS, addAgendaItem, addTeamMember, changeLayout, defaultImageField, droppedMessage, getField, imageSlotKind,
	layoutChangeTargets, layoutName, newContent, setField, setImage,
} from './slide-content.js';
import { askStart, openPlayer, stepIndex } from './player.js';
import { isDeadShareLink, shareLinkChoice } from './share-link.js';
import { POLISH_TEXT, POLISH_WAIT_MS, openPolishDialog, polishDoneMessage, polishSteps } from './slide-polish.js';
import { slideTree } from './slide-render.js';
import { slideTurner } from './slide-turn.js';
import { layoutChangeable, pickingBottombar, pickingTopbar, showPicking, showStagePage, showStageTools, stageView, topbar } from './stage.js';
import {
	importErrorMessage, importFailureMessage, moreStarted, newStockState, normalizeQuery, sameQuery, searchFailed, searchFinished, searchStarted,
	stockPreviewView, stockResultsView, stockSearchView,
} from './stock-photos.js';
import { onSwipe, zoomedIn } from './swipe.js';
import { button, closeDialog, confirmDialog, copyLink, inputDialog, inputScale, onLongPress, openDialog, toast } from './ui.js';

const state = {
	token: location.hash.slice(1),
	status: 'loading', // 'loading' | 'ready' | 'invalid-token' | 'failed'
	deck: null, // GET /api/deck 응답: { title, slides: [{ id, position, layout, content }], ... }
	etag: null, // 지금 덱 버전(ETag). 다음 수정 요청의 If-Match로 보낸다
	images: [], // 이 덱의 이미지(GET /api/deck의 images). 처리 결과를 조회해 덱과 따로 갱신한다
	uploads: [], // 올리는 중인 파일: { key, step: 'queued' | 'preparing' | 'uploading' | 'waiting' | 'failed', message }
	imageFailures: new Set(), // 이 화면을 연 뒤에 실패한 이미지의 ID. 패널이 이유를 문장으로 보여 준다
	// 열려 있는 이미지 패널: { slideId, field, create, change }
	// - create: 새 장에 넣을 사진을 고르는 중일 때 { layout, text }
	// - change: 레이아웃을 바꾸려고 사진을 고르는 중일 때 { slideId, from, layout, content }
	panel: null,
	stock: newStockState(), // 무료 소재 검색(stock-photos.js). 패널을 닫아도 남아서, 다시 열면 보던 결과로 돌아간다
	index: 0, // 보고 있는 슬라이드의 순서
	view: 'slide', // 'slide'(한 장 편집) | 'overview'(전체보기)
	movingId: null, // 전체보기에서 옮기려고 고른 슬라이드의 ID. 없으면 null
	// 강조를 고르는 중일 때 { slideId, layout, content }(emphasis.js). content는 고르던 내용이고, 덱은 [완료]에서만 바꾼다
	picking: null,
};

let api = editApi(state.token);
const root = document.getElementById('app');

function render() {
	turner.cancel();
	keepPicking();
	const scrollY = window.scrollY;
	const knob = document.activeElement?.dataset.knob;
	mount(root, view(state));
	window.scrollTo(0, scrollY);
	showPicking(root, state.picking !== null);
	if (state.picking) {
		repaintEmphasis(root, state.picking.layout, state.picking.content);
		picker.place();
		if (knob) {
			focusKnob(knob);
		}
	}
	renderPanel();
}

// 옆 장으로 넘기기(slide-turn.js). 화면 전체를 다시 그리지 않고 슬라이드와 그 장에 딸린 표시만 바꾼다.
// 보고 있는 장(state.index)은 새 장이 보이는 순간에 바꾼다. 준비하는 동안 누른 칸이 옆 장의 칸으로 읽히지 않는다.
const turner = slideTurner({
	draw: (index) => toDom(slideTree(state.deck.slides[index], drawing({ editable: true }))),
	show: (index, slide, direction) => {
		// 준비하는 동안 글자 칸을 눌러 고치기 시작했으면 넘기지 않는다(입력 칸이 사라진다).
		if (root.querySelector('.slot-input')) {
			return;
		}
		state.index = index;
		showStagePage(root, { slides: state.deck.slides, index }, slide, direction, drawing());
	},
});

// 강조를 고르는 동안의 손(emphasis-picker.js). 고르던 내용은 state.picking에만 두고, 저장은 [완료]가 한다.
const picker = emphasisPicker(root, {
	picking: () => state.picking,
	change: changeEmphasis,
	moved: noticeOneEmphasis,
});

function currentSlide() {
	return state.deck.slides[state.index];
}

// 슬라이드를 그릴 때 그리기 모듈에 넘기는 값. 이미지는 ID로 찾을 수 있게 넘긴다. 테마는 덱의 것 하나다.
function drawing(options = {}) {
	return { images: imageMap(state.images), theme: state.deck.theme, ...options };
}

// ── 서버와 맞추기 ──

async function load() {
	const { data, etag } = await api.getDeck();
	state.deck = data;
	state.images = data.images ?? [];
	state.etag = etag;
	// 지난번에 처리 중이던 이미지가 있으면 이어서 결과를 기다린다.
	watchProcessingImages();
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
 * @param quiet 사용자가 시킨 일이 아닌 뒷정리면 true. 실패해도 알리지 않고 화면을 되돌리지도 않는다.
 *   덱 버전이 달라져서 실패한 것이면, 사용자의 다음 수정이 412를 받을 때 평소대로 다시 읽고 알린다
 * @returns 성공하면 true
 */
function mutate(request, apply, { quiet = false } = {}) {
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
			if (quiet) {
				return false;
			}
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

	// 입력 칸(textarea)은 값을 글자로만 다룬다. 칸의 글꼴·정렬을 그대로 물려받는다(slide.css .slot-input).
	// iPhone은 글자가 16px보다 작은 입력 칸에 들어가면 화면을 키우고 되돌리지 않는다. 글자가 작은 칸은 입력 칸의 글자를
	// 16px로 두고, 칸의 글자와 같은 크기로 보이게 줄여 그린다.
	const scale = inputScale(parseFloat(getComputedStyle(slot).fontSize));
	const input = toDom(h('textarea', {
		class: scale < 1 ? 'slot-input slot-input--small' : 'slot-input',
		cssVars: { '--input-scale': scale },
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
	// 줄여 그린 입력 칸은 차지하는 자리까지 줄지는 않는다. 그래서 칸의 자리는 같은 글을 담은 보이지 않는 글이 잡고,
	// 입력 칸은 그 위에 겹쳐 놓는다. 고치는 동안에도 칸의 높이가 슬라이드에 그려질 높이와 같다.
	const box = toDom(h('span', { class: 'slot-edit' }, [h('span', { class: 'slot-edit__sizer', 'aria-hidden': 'true' }, [sizerText(original)])]));
	const sizer = box.firstChild;
	box.append(input);
	input.addEventListener('input', () => {
		sizer.replaceChildren(sizerText(input.value));
		fitHeight(input);
	});
	input.addEventListener('blur', () => {
		// 한 줄짜리 칸에 여러 줄을 붙여 넣으면 한 줄로 잇는다.
		const value = multiline ? input.value : input.value.replace(/\s*\n\s*/g, ' ');
		finishEditing(slot, slideId, field, cancelled ? original : value, original);
	}, { once: true });

	slot.classList.remove('is-empty');
	slot.replaceChildren(box);
	fitHeight(input);
	input.focus();
	input.setSelectionRange(input.value.length, input.value.length);
}

// 자리를 잡는 글. 끝에 폭이 없는 글자를 붙여서, 빈 칸이나 줄바꿈으로 끝난 글도 마지막 줄의 높이를 차지하게 한다.
function sizerText(value) {
	return `${value}\u200b`;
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
		// 글이 길어지거나 짧아지면 슬라이드 아래의 버튼도 달라진다(글 다듬기).
		showStageTools(root, slide);
	}
	else {
		// 구성원이나 목차 항목이 빠져 칸 수가 달라졌다.
		render();
	}
}

/** 슬라이드 내용을 통째로 바꿔 저장한다(PUT). 화면 상태는 먼저 고치고, 실패하면 recover가 서버 상태로 되돌린다. */
// 내용을 고쳐 저장한다. layout을 주면 레이아웃도 함께 바꾼다(서버는 같은 PUT으로 받는다).
function saveContent(slide, content, layout = slide.layout) {
	const changed = { ...slide, layout, content };
	state.deck.slides = replaceSlide(state.deck.slides, changed);
	mutate((etag) => api.replaceSlide(etag, slide.id, { layout, content }));
	return changed;
}

// ── 강조 고르기: 슬라이드 아래의 [강조]나 단어 길게 누르기 ──

/**
 * 강조를 고르기 시작한다. 화면을 다시 그리지 않고 막대만 바꾼다. 길게 누른 손가락이 닿아 있는 칸이 사라지면 이어서 그을 수 없다.
 *
 * @param press 길게 눌러 들어왔으면 그 손가락(ui.js onLongPress). 그 단어로 옮기고, 떼지 않고 그으면 넓어진다
 */
function startPicking(press = null) {
	turner.cancel();
	// 방금 넘긴 장이 아직 들어오는 중이면 자리에 놓는다. 움직이는 중에 재면 손잡이가 어긋난다.
	root.querySelector('.stage__slide > .slide:last-child').getAnimations().forEach((animation) => animation.finish());
	const { id, layout, content } = currentSlide();
	state.picking = { slideId: id, layout, content };
	showPicking(root, true);
	picker.place();
	if (press) {
		picker.hold(press);
	}
	else {
		focusKnob('end');
	}
}

function focusKnob(side) {
	root.querySelector(`[data-knob="${side}"]`)?.focus({ preventScroll: true });
}

function changeEmphasis(range) {
	const { layout, content } = state.picking;
	state.picking = { ...state.picking, content: withEmphasis(layout, content, range) };
	repaintEmphasis(root, layout, state.picking.content);
}

// [전체 칠하기]: 첫 글 칸 전체. 고르기 전과 같은 모습이다.
function paintAll() {
	const { layout, content } = state.picking;
	const [field] = emphasisFields(layout);
	changeEmphasis({ field, start: 0, end: content[field].length });
	picker.place();
}

// 강조를 처음 옮긴 뒤에 한 번만 알린다.
let oneEmphasisNoticed = false;

function noticeOneEmphasis() {
	if (!oneEmphasisNoticed) {
		oneEmphasisNoticed = true;
		toast('강조는 한 장에 하나예요. 다른 곳을 누르면 옮겨 가요.');
	}
}

/** 고르기를 끝낸다. save가 true이고 바뀐 것이 있을 때만 한 번 저장한다. 아니면 들어오기 전의 모습으로 돌아간다. */
function endPicking(save) {
	const { picking } = state;
	if (picking === null) {
		return;
	}
	state.picking = null;
	picker.cancel();
	const before = currentSlide();
	const content = save ? pickedContent(before, picking) : null;
	const slide = content ? saveContent(before, content) : before;
	repaintEmphasis(root, slide.layout, slide.content);
	showPicking(root, false);
	showStageTools(root, slide);
	picker.place();
	root.querySelector('[data-key="emphasis"]').focus({ preventScroll: true });
}

// 화면을 다시 그리기 전에: 끌던 것은 놓고 고르던 범위는 남긴다. 다른 기기에서 그 장을 지웠거나 글을 고쳤으면 고르기를 그만둔다.
// 다른 기기에서 앞에 장을 넣으면 순서가 밀린다. 고르던 장을 계속 보여 준다.
function keepPicking() {
	picker.cancel();
	state.picking = state.status === 'ready' ? resumePicking(state.picking, state.deck.slides) : null;
	if (state.picking) {
		state.index = state.deck.slides.findIndex((slide) => slide.id === state.picking.slideId);
	}
}

// ── 새 장: 레이아웃 고르기 ──

// "어떤 모양으로 만들까요?" 강조 레이아웃 4개 + 구성원·목차. 강조할 글자는 만든 뒤에 고른다(고르기 전에는 글 전체).
async function openLayoutPicker() {
	const choices = (group) => h('div', { class: 'layout-grid' }, LAYOUT_CHOICES.filter((choice) => choice.group === group).map(layoutChoice));
	const answer = await openDialog({
		title: '어떤 모양으로 만들까요?',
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
	// 필수 칸을 먼저 받는다. 빈 슬라이드는 서버가 거부한다(레이아웃 규칙).
	let text = null;
	if (choice.first) {
		text = await inputDialog({ title: choice.name, label: choice.first, multiline: choice.multiline, okLabel: choice.needsImage ? '사진 고르기' : '만들기', okIcon: choice.needsImage ? 'image' : 'plus' });
		if (text === null) {
			return;
		}
	}
	if (choice.needsImage) {
		// 사진이 필수인 레이아웃은 사진까지 고른 뒤에 만든다. 패널에서 사진을 누르면 pickImage가 슬라이드를 만든다.
		await openImagePanel({ create: { layout: choice.layout, text } });
		return;
	}
	await addSlide(choice.layout, newContent(choice.layout, text));
}

// 고르기 화면의 미리보기도 같은 그리기 모듈로 그린다.
function layoutChoice(choice) {
	return h('button', { type: 'button', class: 'layout-choice', onclick: (event) => closeDialog(event, choice.layout) }, [
		h('span', { class: 'layout-choice__preview', 'aria-hidden': 'true' }, [slideTree({ layout: choice.layout, content: choice.sample }, { theme: state.deck.theme })]),
		h('span', { class: 'layout-choice__name' }, [choice.name]),
	]);
}

/** 새 슬라이드를 넣고 그 장으로 간다. 자리를 주지 않으면 보고 있는 장 바로 뒤다(뒷표지를 보고 있으면 뒷표지 앞). */
async function addSlide(layout, content, position = positionAfter(state.deck.slides, state.index)) {
	const added = await mutate((etag) => api.addSlide(etag, { layout, content, position }), (slide) => {
		state.deck.slides = insertSlide(state.deck.slides, slide);
		state.index = slide.position;
		state.view = 'slide';
	});
	if (added) {
		render();
	}
}

// ── 레이아웃 바꾸기: 위 툴바의 [레이아웃](강조 레이아웃끼리만) ──

// 고르기 → (버려지는 칸이 있으면) 확인 → (필수 글이 비면) 입력 → (필수 사진이 없으면) 이미지 패널 → 저장.
// 어느 단계에서든 닫으면 바꾸지 않는다. 옮기는 규칙은 slide-content.js의 changeLayout에 있다.
async function openLayoutChange() {
	const { id: slideId, layout: from } = currentSlide();
	const targets = layoutChangeTargets(from);
	const answer = await openDialog({
		title: '어떤 레이아웃으로 바꿀까요?',
		sheet: true,
		body: [h('div', { class: 'layout-grid' }, targets.map(layoutChoice))],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	const choice = targets.find((candidate) => candidate.layout === answer);
	const slide = state.deck.slides.find((candidate) => candidate.id === slideId);
	// 고르는 사이에 서버에서 다시 읽어 그 장이 없어졌거나 다른 레이아웃이 됐으면 그만둔다.
	if (!choice || slide?.layout !== from) {
		return;
	}
	const change = changeLayout(from, slide.content, choice.layout);
	if (change.dropped.length > 0) {
		const confirmed = await confirmDialog({
			title: `${choice.name} 레이아웃으로 바꿀까요?`,
			message: droppedMessage(change.dropped),
			okLabel: '바꾸기',
		});
		if (!confirmed) {
			return;
		}
	}
	let content = change.content;
	if (change.missing.text) {
		// 새 장을 만들 때와 같은 칸을 같은 이름으로 받는다.
		const text = await inputDialog({
			title: choice.name,
			label: choice.first,
			multiline: choice.multiline,
			okLabel: change.missing.image ? '사진 고르기' : '바꾸기',
			okIcon: change.missing.image ? 'image' : 'check',
		});
		if (text === null) {
			return;
		}
		content = setField(content, change.missing.text, text);
	}
	if (change.missing.image) {
		// 패널에서 사진을 누르면 placeImage가 그 사진을 넣어 바꾼다. 고르지 않고 닫으면 바뀌지 않는다.
		await openImagePanel({ change: { slideId, from, layout: choice.layout, content } });
		return;
	}
	applyLayoutChange({ slideId, from, layout: choice.layout, content });
}

function applyLayoutChange({ slideId, from, layout, content }) {
	const slide = state.deck.slides.find((candidate) => candidate.id === slideId);
	if (slide?.layout !== from) {
		return;
	}
	saveContent(slide, content, layout);
	render();
}

// ── 글 다듬기: 슬라이드 아래의 [글 다듬기](한 문장, 사진+글) ──

// 창의 흐름과 문장은 slide-polish.js에 있다. 여기서는 창을 이 화면의 수정 줄(mutate)에 잇기만 한다.
// 서버는 저장된 글을 읽으므로, 고치던 글의 저장이 끝난 뒤에 제안을 요청한다.
async function openPolish() {
	const { id: slideId } = currentSlide();
	const suggestion = await openPolishDialog({
		slide: currentSlide(),
		request: async () => {
			await savesSettled();
			return api.polishSlide(slideId, POLISH_WAIT_MS);
		},
		unauthorized: () => {
			state.status = 'invalid-token';
			render();
		},
	});
	if (!suggestion) {
		return;
	}
	const steps = polishSteps(state.deck.slides, slideId, suggestion);
	if (!steps) {
		toast(POLISH_TEXT.stale);
		return;
	}
	// 받아들인 제안은 평소의 수정 요청으로 저장한다(새 장 추가 → 지금 장 수정). 하나가 실패하면 멈춘다(mutate가 서버 상태로 되돌리고 알린다).
	for (const step of steps) {
		const saved = step.kind === 'add'
			? await mutate((etag) => api.addSlide(etag, step.body), (added) => {
				state.deck.slides = insertSlide(state.deck.slides, added);
			})
			: await mutate((etag) => api.replaceSlide(etag, step.slideId, step.body), (changed) => {
				state.deck.slides = replaceSlide(state.deck.slides, changed);
			});
		if (!saved) {
			return;
		}
	}
	render();
	toast(polishDoneMessage(suggestion));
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

// ── 이미지: 올리기와 처리 결과 ──
// 이미지 처리는 덱 버전을 올리지 않는다. 그래서 이미지 목록은 수정 요청의 줄(mutate)과 따로 읽고 갱신한다.
// 슬라이드에 사진을 넣는 것은 슬라이드 내용 수정이라 saveContent(mutate)를 거친다.
// 이미지 삭제도 덱 버전을 올리는 요청이라 mutate를 거친다(아래 "이미지 지우기").

// 결과를 기다리는 중인 이미지: ID → 끝나면 그 이미지를 주는 약속. 같은 이미지를 두 번 조회하지 않게 한다.
const watching = new Map();
// 파일은 한 장씩 줄여서 올린다. 큰 사진을 푸는 메모리가 한 장 몫으로 묶이고, 서버 대기열에도 한 장씩 들어간다.
// 처리 결과는 기다리지 않고 다음 장으로 넘어간다.
let uploadQueue = Promise.resolve();
let uploadCount = 0;

// 이미지 상태가 바뀐 뒤 다시 그린다. 글자를 고치는 중이면 슬라이드는 건드리지 않는다(입력 칸이 사라진다).
function renderImages() {
	if (state.status === 'ready' && !root.querySelector('.slot-input')) {
		render();
	}
	else {
		renderPanel();
	}
}

/** 이미지 목록을 서버에서 다시 읽는다. 화면을 떠나 있던 사이에 끝난 처리 결과가 여기서 들어온다. */
async function refreshImages() {
	try {
		const { data } = await api.listImages();
		state.images = data;
		watchProcessingImages();
		renderImages();
	}
	catch {
		// 목록을 못 읽어도 편집은 계속할 수 있다. 패널을 다시 열 때 또 읽는다.
	}
}

function watchProcessingImages() {
	state.images.filter((image) => image.status === 'PROCESSING').forEach((image) => watchImage(image.id));
}

/**
 * 이미지 하나의 처리가 끝날 때까지 조회하고 결과를 목록에 반영한다.
 *
 * @returns 끝난 이미지(READY나 FAILED)를 주는 약속. 결과를 알 수 없으면 null(오래 걸려 그만 기다렸거나, 기록이 사라졌거나, 토큰이 바뀜).
 *   올린 사진은 결과를 기다리지 않고 넘어가고, 무료 소재의 [넣기]는 이 결과를 받아 칸에 넣는다
 */
function watchImage(imageId) {
	if (!watching.has(imageId)) {
		watching.set(imageId, settleImage(imageId));
	}
	return watching.get(imageId);
}

async function settleImage(imageId) {
	let image;
	try {
		image = await waitForImage(api, imageId);
	}
	catch (error) {
		watching.delete(imageId);
		if (error instanceof ApiError && error.status === 401) {
			return null;
		}
		// 404: 합쳐진 기록이 사라졌다. 이 줄을 지우고 서버의 목록을 다시 읽는다(사진은 먼저 있던 이미지로 목록에 있다).
		state.images = state.images.filter((candidate) => candidate.id !== imageId);
		toast('사진 하나의 처리 결과를 확인하지 못해 목록을 다시 불러왔어요.');
		await refreshImages();
		return null;
	}
	watching.delete(imageId);
	// null이면 오래 기다려도 끝나지 않은 것이다. 처리 중으로 두고, 목록을 다시 읽을 때 이어서 기다린다.
	if (image) {
		if (image.status === 'FAILED') {
			state.imageFailures.add(image.id);
		}
		// 같은 사진을 다시 올렸으면 응답의 id가 먼저 있던 이미지의 것이다. 요청한 ID의 줄은 없어진다.
		state.images = upsertImage(state.images, imageId, image);
	}
	renderImages();
	return image;
}

/** 고른 파일들을 올리는 줄에 세운다. */
function uploadFiles(files) {
	for (const file of files) {
		const upload = { key: ++uploadCount, step: 'queued', message: null };
		state.uploads = [...state.uploads, upload];
		uploadQueue = uploadQueue.then(() => uploadFile(upload, file));
	}
	renderPanel();
}

async function uploadFile(upload, file) {
	const setStep = (step) => {
		upload.step = step;
		renderPanel();
	};
	try {
		setStep('preparing');
		const blob = await prepareFile(file);
		const imageId = await uploadImage(api, blob, { onStep: setStep });
		state.uploads = state.uploads.filter((candidate) => candidate !== upload);
		state.images = upsertImage(state.images, imageId, { id: imageId, status: 'PROCESSING' });
		watchImage(imageId);
	}
	catch (error) {
		// 올리지 못한 이유를 패널에 문장으로 남긴다. 이 파일만 실패하고 다음 파일은 계속 올린다.
		upload.step = 'failed';
		upload.message = errorMessage(error);
	}
	renderPanel();
}

// ── 이미지 지우기 ──
// 삭제는 덱을 바꾸는 요청이다(If-Match, 덱 버전이 오른다). 슬라이드 수정과 같은 줄(mutate)에 세워 차례로 보낸다.
// 그래서 "칸에서 사진을 뺀 저장"이 먼저 서버에 닿은 뒤에 그 사진의 삭제가 간다.

/** 패널에서 사진을 길게 눌렀을 때. 쓰이는 사진이면 어느 장인지 알리고, 아니면 확인을 받아 지운다. */
async function deleteImage(imageId) {
	// 서버도 409(IMAGE_IN_USE)로 거절한다. 화면은 보내기 전에 어느 장에서 쓰는지까지 알려 준다.
	const usedIn = slidesUsingImage(state.deck.slides, imageId);
	if (usedIn.length > 0) {
		toast(imageInUseMessage(usedIn));
		return;
	}
	const confirmed = await confirmDialog({
		title: '이 사진을 지울까요?',
		message: '이 발표자료의 사진 목록에서 사라져요. 지우면 되돌릴 수 없어요.',
		okLabel: '삭제',
		okIcon: 'trash',
		danger: true,
	});
	if (!confirmed) {
		return;
	}
	const deleted = await mutate((etag) => api.deleteImage(etag, imageId), () => forgetImage(imageId));
	if (deleted) {
		renderPanel();
	}
}

function forgetImage(imageId) {
	state.images = state.images.filter((image) => image.id !== imageId);
	state.imageFailures.delete(imageId);
}

/**
 * 실패한 이미지를 덱에서 조용히 지운다. 화면에 보이지 않는데 덱당 이미지 수 상한을 차지하기 때문이다.
 * 한 장씩 차례로 보내고(삭제마다 덱 버전이 오른다), 한 번 막히면 그만둔다. 남은 것은 다시 시도하지 않는다.
 * 패널을 닫을 때만 부른다. 덱을 열 때는 지우지 않는다(여는 것만으로 덱 버전이 오르면 공유 조회의 ETag가 내용 변화 없이 바뀐다).
 */
async function discardImages(imageIds) {
	for (const imageId of imageIds) {
		const deleted = await mutate((etag) => api.deleteImage(etag, imageId), () => forgetImage(imageId), { quiet: true });
		if (!deleted) {
			return;
		}
	}
}

// ── 이미지 패널: 아래에서 올라오는 판. 출처 버튼 + 이 덱에서 쓴 이미지 ──

/**
 * 이미지 패널을 연다.
 *
 * @param field 사진을 넣을 칸의 경로. 없으면 지금 장의 기본 칸(구성원 페이지는 사진이 없는 첫 사람)
 * @param create 새 장을 만드는 중이면 { layout, text }. 사진을 고르면 그 사진으로 슬라이드를 만든다
 * @param change 레이아웃을 바꾸는 중이면 { slideId, from, layout, content }. 사진을 고르면 그 사진을 넣어 바꾼다
 */
async function openImagePanel({ field = null, create = null, change = null } = {}) {
	// 새 장이나 바뀔 레이아웃에 넣을 사진을 고를 때는 지금 장의 칸(조정 버튼)을 보여 주지 않는다.
	const slide = create || change ? null : currentSlide();
	state.panel = {
		slideId: slide?.id ?? null,
		field: slide ? field ?? defaultImageField(slide.layout, slide.content) : null,
		create,
		change,
	};
	// 지난번에 보여 준 올리기 실패는 치운다.
	state.uploads = state.uploads.filter((upload) => upload.step !== 'failed');
	// 패널은 항상 이 덱의 이미지부터 보여 준다. 검색 결과는 남아 있어서 [무료 소재]를 누르면 보던 곳으로 돌아간다.
	state.stock.open = false;
	refreshImages();
	const closed = openDialog({
		title: '이미지',
		sheet: true,
		// [검색] 버튼과 검색 칸의 Enter는 이 대화상자 폼의 제출로 온다. 검색만 하고 닫지 않는다.
		onSubmit: (value) => {
			if (value === 'stock-search') {
				searchStock();
				return false;
			}
			return true;
		},
		body: [
			// 파일 고르기는 다시 그려지는 곳 바깥에 둔다. 고르는 사이에 패널이 다시 그려져도 고른 파일을 잃지 않는다.
			h('input', {
				class: 'image-panel__file',
				type: 'file',
				accept: ACCEPTED_TYPES.join(','),
				multiple: true,
				hidden: true,
				tabindex: '-1',
				'aria-hidden': 'true',
				onchange: (event) => {
					uploadFiles([...event.currentTarget.files]);
					event.currentTarget.value = ''; // 같은 파일을 다시 골라도 change가 일어나게 비운다
				},
			}),
			h('div', { class: 'image-panel' }, [panelTree()]),
			// 무료 소재 검색. 검색어 입력 줄은 다시 그려지는 곳 바깥에 둔다(치는 중에 바뀌면 한글 조합이 끊기고 자판이 내려간다).
			// 결과만 renderStock이 다시 그린다. [무료 소재]를 켜기 전에는 숨겨 둔다.
			h('div', { class: 'stock-panel', hidden: true }, [
				stockSearchView(state.stock.query),
				h('div', { class: 'stock-panel__results' }),
			]),
		],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	listenForImageDelete(document.querySelector('.image-panel'));
	// 미리보기의 사진을 끌어 보일 위치를 정한다(image-move.js). 끄는 동안에는 미리보기만 움직이고, 손가락을 모두 뗐을 때 한 번 저장한다.
	onPhotoMove(document.querySelector('.image-panel'), {
		current: () => (state.panel ? cropTarget({ slide: panelSlide(), field: state.panel.field, images: state.images }) : null),
		save: (crop) => changeSlot((slot) => ({ ...slot, crop })),
	});
	// 결과를 보던 위치를 기억한다. 패널을 닫았다 열어도, 이 덱의 이미지를 보다 돌아와도 그 자리에서 이어 본다.
	panelDialog().addEventListener('scroll', (event) => {
		if (state.stock.open) {
			state.stock.scrollTop = event.currentTarget.scrollTop;
		}
	}, { passive: true });
	await closed;
	state.panel = null;
	// 패널을 닫으면 실패 문장도 닫힌다. 문장으로 알린 실패한 이미지는 더 쓸 데가 없으므로 덱에서 지운다.
	const noticed = unusedFailures(state.images, state.deck.slides).filter((imageId) => state.imageFailures.has(imageId));
	state.imageFailures.clear();
	discardImages(noticed);
}

// 사진 지우기: 길게 누르기(마우스는 오른쪽 버튼) → 확인 창. 전체보기에서 슬라이드를 지우는 것과 같은 조작이다.
// 짧게 누르면 지금처럼 칸에 넣는다. 키보드로는 사진에 포커스를 두고 Delete(맥은 ⌫)를 누른다.
// host는 패널을 다시 그려도 남아 있는 바깥 요소다.
function listenForImageDelete(host) {
	const imageIdOf = (tile) => Number(tile.dataset.imageId);
	onLongPress(host, '.image-tile[data-image-id]', (tile) => deleteImage(imageIdOf(tile)));
	host.addEventListener('keydown', (event) => {
		const tile = event.target.closest('.image-tile[data-image-id]');
		if (tile && (event.key === 'Delete' || event.key === 'Backspace')) {
			event.preventDefault();
			deleteImage(imageIdOf(tile));
		}
	});
}

function panelSlide() {
	return state.deck.slides.find((slide) => slide.id === state.panel?.slideId) ?? null;
}

function panelDialog() {
	return document.querySelector('.image-panel')?.closest('dialog') ?? null;
}

function panelTree() {
	return imagePanelView({
		slide: panelSlide(),
		field: state.panel.field,
		creating: state.panel.create && layoutName(state.panel.create.layout),
		changing: state.panel.change && layoutName(state.panel.change.layout),
		images: state.images,
		uploads: state.uploads,
		failures: state.imageFailures,
		theme: state.deck.theme,
		stockOpen: state.stock.open,
	}, panelActions);
}

// 열려 있는 패널을 지금 상태로 다시 그린다. 키보드로 쓰는 사람이 자리를 잃지 않게 같은 버튼에 포커스를 돌려준다.
function renderPanel() {
	const host = document.querySelector('.image-panel');
	if (!host || !state.panel) {
		return;
	}
	const key = host.contains(document.activeElement) ? document.activeElement.dataset.key : null;
	mount(host, panelTree());
	if (key) {
		host.querySelector(`[data-key="${key}"]:not(:disabled)`)?.focus();
	}
}

// 지금 칸의 이미지 칸 값을 바꿔 저장하고 슬라이드와 패널을 다시 그린다.
function changeSlot(change) {
	const slide = panelSlide();
	const slot = slide && state.panel.field ? getField(slide.content, state.panel.field) : null;
	if (!slot) {
		return;
	}
	saveContent(slide, setImage(slide.content, state.panel.field, change(slot, imageSlotKind(slide.layout))));
	render();
}

/**
 * 지금 패널이 가리키는 자리에 이 이미지를 넣는다. 올린 사진을 누른 것과 무료 소재의 [넣기]가 모두 여기로 온다.
 * - 새 장을 만드는 중이면 그 사진으로 슬라이드를 만들고, 레이아웃을 바꾸는 중이면 그 사진을 넣어 바꾼다
 * - 지금 장에 사진 칸이 없으면 그 사진이 든 사진 꽉 장을 바로 뒤에 만든다. 장과 사진이 요청 하나라서,
 *   서버가 거절하면(412, 그 사이 지워진 사진 등) 아무것도 생기지 않고 평소처럼 다시 읽고 이유를 알린다(mutate)
 */
function placeImage(imageId) {
	const { create, change, field, slideId } = state.panel;
	if (create) {
		addSlide(create.layout, newContent(create.layout, create.text, { imageId }));
		return;
	}
	if (change) {
		applyLayoutChange({ ...change, content: setImage(change.content, 'image', { imageId }) });
		return;
	}
	const photoSlide = photoSlideAfter(state.deck.slides, slideId, imageId);
	if (photoSlide) {
		addSlide(photoSlide.layout, photoSlide.content, photoSlide.position);
		return;
	}
	const slide = panelSlide();
	const current = getField(slide.content, field);
	if (current?.imageId !== imageId) {
		// 사진을 바꾸면 보일 영역은 버린다(영역은 사진의 비율에 맞춰 만든 값이다). 표시 방식은 그대로 둔다.
		saveContent(slide, setImage(slide.content, field, current?.fit ? { imageId, fit: current.fit } : { imageId }));
		render();
	}
}

const panelActions = {
	upload: (event) => {
		const picker = event.currentTarget.closest('dialog').querySelector('.image-panel__file');
		// 올리는 과정(줄이는 중 → 처리 중)은 이 덱의 이미지에 보인다. 검색을 보던 중이면 그쪽으로 돌아간다.
		if (state.stock.open) {
			panelActions.toggleStock();
		}
		picker.click();
	},

	// [무료 소재]: "이 덱에서 쓴 이미지" 자리를 검색으로 바꾸거나 되돌린다.
	toggleStock: () => {
		state.stock.open = !state.stock.open;
		renderPanel();
		renderStock();
		const dialog = panelDialog();
		if (!state.stock.open) {
			dialog.scrollTop = 0;
			return;
		}
		// 보던 결과가 있으면 그 자리로, 없으면 바로 칠 수 있게 검색 칸으로 간다.
		dialog.scrollTop = state.stock.scrollTop;
		if (state.stock.page === 0 && !state.stock.loading) {
			stockInput().focus();
		}
	},

	selectField: (field) => {
		state.panel.field = field;
		renderPanel();
	},

	// 사진을 누르면 지금 칸에 넣고 패널을 닫는다. 새 장을 만드는 중이거나 지금 장에 사진 칸이 없으면 그 사진으로 슬라이드를 만든다.
	pick: (event, imageId) => {
		if (!hasImageTarget()) {
			toast('사진을 넣을 장을 찾지 못했어요. 이미지 창을 닫고 다시 열어 주세요.');
			return;
		}
		closeDialog(event, 'picked');
		placeImage(imageId);
	},

	// 표시 방식. 전체 보이기로 바꿔도 보일 영역은 남겨서, 채우기로 돌아오면 고른 위치가 그대로다.
	setFit: (fit) => changeSlot((slot) => ({ ...slot, fit })),

	// [처음 위치로]: 저장된 영역을 지운다. 영역이 없으면 가운데 기준으로 칸을 꽉 채워 그린다(넣었을 때의 모습).
	resetCrop: () => changeSlot(({ crop, ...slot }) => slot),

	remove: () => {
		const slide = panelSlide();
		saveContent(slide, setImage(slide.content, state.panel.field, null));
		render();
	},
};

// 고른 사진이 갈 곳이 있는가: 새 장을 만드는 중이거나, 레이아웃을 바꾸는 중이거나, 패널을 연 장이 그대로 있다
// (그 장에 사진 칸이 없으면 바로 뒤에 사진 꽉 장을 만든다). 패널을 연 사이에 그 장이 없어졌을 때만 false다.
function hasImageTarget() {
	return state.panel !== null && (state.panel.create !== null || state.panel.change !== null || panelSlide() !== null);
}

// ── 무료 소재(Pixabay): 검색 → 크게 보기 → 넣기 ──
// 검색 상태는 state.stock 하나다(stock-photos.js의 순수 함수가 새 상태를 만든다).
// 검색 요청은 [검색]과 [더 보기]를 눌렀을 때만 보낸다. 서버가 IP마다 1분 30회로 묶고, 보낸 검색은 Pixabay 한도를 쓴다.

// 보낸 검색의 번호. 응답이 왔을 때 이 번호가 달라져 있으면 그 사이 다른 검색을 보낸 것이라 버린다.
let stockRequest = 0;
// 가져오는 중인 사진: Pixabay 사진 ID → 끝난 이미지를 주는 약속. 같은 사진의 [넣기]를 다시 눌러도 요청은 하나다.
const stockImports = new Map();

function stockInput() {
	return document.querySelector('.stock-panel input');
}

// 검색 결과를 지금 상태로 다시 그린다. 검색어 입력 줄은 건드리지 않는다.
function renderStock() {
	const host = document.querySelector('.stock-panel');
	if (!host || !state.panel) {
		return;
	}
	host.hidden = !state.stock.open;
	const results = host.querySelector('.stock-panel__results');
	const key = results.contains(document.activeElement) ? document.activeElement.dataset.key : null;
	mount(results, stockResultsView(state.stock, stockActions));
	if (key) {
		results.querySelector(`[data-key="${key}"]`)?.focus();
	}
}

function searchStock() {
	const input = stockInput();
	const query = normalizeQuery(input.value);
	if (query === '') {
		input.focus();
		return;
	}
	// 손가락으로 쓰는 화면에서는 자판을 내려 결과가 보이게 한다.
	if (matchMedia('(pointer: coarse)').matches) {
		input.blur();
	}
	// 같은 검색어를 또 누르면 받은 결과를 그대로 둔다. 안 됐던 검색은 다시 보낸다.
	const { stock } = state;
	if (sameQuery(query, stock.query) && (stock.loading || (stock.page > 0 && stock.problem === null))) {
		return;
	}
	loadStockPage(query, 1);
}

async function loadStockPage(query, page) {
	const request = ++stockRequest;
	state.stock = page === 1 ? searchStarted(state.stock, query) : moreStarted(state.stock);
	renderStock();
	let settle;
	try {
		const { data } = await api.searchStockPhotos(query, page);
		settle = (stock) => searchFinished(stock, page, data);
	}
	catch (error) {
		if (error instanceof ApiError && error.status === 401) {
			state.status = 'invalid-token';
			render();
		}
		settle = (stock) => searchFailed(stock, error);
	}
	if (request !== stockRequest) {
		return;
	}
	state.stock = settle(state.stock);
	renderStock();
}

const stockActions = {
	more: () => {
		const { stock } = state;
		if (!stock.loading && !stock.end) {
			loadStockPage(stock.query, stock.page + 1);
		}
	},
	preview: (photo) => previewStockPhoto(photo),
};

/**
 * 사진 하나를 덱으로 가져오고 처리가 끝날 때까지 기다린다.
 * 이번에 이미 가져온 사진이면 서버에 다시 보내지 않고 그 이미지를 쓴다. 가져오는 중이면 그 요청의 결과를 함께 기다린다.
 *
 * @returns 끝난 이미지(READY나 FAILED). 결과를 알 수 없으면 null(watchImage와 같다)
 * @throws ApiError 가져오기 요청이 거절된 경우(404, 429, 503, 400). 덱 이미지는 생기지 않았다
 */
function importStockPhoto(photoId) {
	if (!stockImports.has(photoId)) {
		stockImports.set(photoId, fetchStockPhoto(photoId).finally(() => stockImports.delete(photoId)));
	}
	return stockImports.get(photoId);
}

async function fetchStockPhoto(photoId) {
	const { imported } = state.stock;
	let image = state.images.find((candidate) => candidate.id === imported.get(photoId));
	if (!image || image.status === 'FAILED') {
		({ data: image } = await api.importStockPhoto(photoId));
		imported.set(photoId, image.id);
		state.images = upsertImage(state.images, image.id, image);
		renderPanel();
	}
	if (image.status === 'READY') {
		return image;
	}
	const finished = await watchImage(image.id);
	if (finished?.status === 'READY') {
		// 이 덱에 같은 사진이 먼저 있었으면 응답의 id가 그 이미지의 것이다.
		imported.set(photoId, finished.id);
	}
	else {
		imported.delete(photoId);
	}
	return finished;
}

/**
 * 검색 결과의 사진을 크게 보는 창. [넣기]를 누르면 가져오고, 처리가 끝나면 지금 칸에 넣고 패널까지 닫는다.
 * - 처리 중인 사진을 칸에 먼저 넣지 않는다. 끝난 것(READY)만 넣으므로 실패한 사진이 슬라이드에 남지 않는다
 * - 기다리는 동안 버튼은 꺼져 있다. 창을 닫으면 넣지 않는다(가져온 사진은 "이 덱에서 쓴 이미지"에 남는다)
 */
async function previewStockPhoto(photo) {
	const flow = { step: 'idle', message: null };
	let closed = false;
	const dialogClosed = openDialog({
		title: '미리보기',
		sheet: true,
		body: [h('div', { 'data-stock-preview': true })],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	const host = document.querySelector('dialog [data-stock-preview]');
	dialogClosed.then(() => {
		closed = true;
	});

	const draw = () => {
		if (closed) {
			return;
		}
		const hadFocus = host.contains(document.activeElement);
		mount(host, stockPreviewView(photo, { ...flow, canInsert: hasImageTarget() }, { insert }));
		if (hadFocus) {
			host.querySelector('[data-key]:not(:disabled)')?.focus();
		}
	};

	const fail = (message) => {
		flow.step = 'failed';
		flow.message = message;
		draw();
	};

	async function insert() {
		if (flow.step === 'working' || !hasImageTarget()) {
			return;
		}
		flow.step = 'working';
		draw();
		let image;
		try {
			image = await importStockPhoto(photo.id);
		}
		catch (error) {
			if (error instanceof ApiError && error.status === 401) {
				state.status = 'invalid-token';
				render();
			}
			fail(importErrorMessage(error));
			return;
		}
		if (image === null) {
			fail('처리 결과를 아직 받지 못했어요. 끝나면 "이 덱에서 쓴 이미지"에 나타나요.');
		}
		else if (image.status !== 'READY') {
			fail(importFailureMessage(image.failureReason));
		}
		else if (!closed && hasImageTarget()) {
			host.closest('dialog').close('inserted');
			panelDialog().close('picked');
			placeImage(image.id);
		}
		else if (!closed) {
			// 가져오는 사이에 넣을 장이 없어졌다. "가져오는 중"에 멈춰 있지 않게 다시 그린다(넣을 수 없다는 문장이 보인다).
			flow.step = 'idle';
			draw();
		}
	}

	draw();
	// 창이 열리면 주된 행동([넣기])에 포커스를 둔다. 넣을 장이 없어져 꺼져 있으면 [닫기]에 남는다.
	host.querySelector('[data-key="insert"]:not(:disabled)')?.focus();
	await dialogClosed;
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

// ── 재생: 처음부터 또는 보고 있는 장부터. 종료하면 재생에서 보던 장으로 돌아온다 ──

async function play() {
	const start = await askStart(state.index);
	if (start === null) {
		return;
	}
	// 재생 화면이 화면 전체를 덮는 동안 편집 화면은 숨긴다(뒤에서 스크롤되거나 Tab으로 닿지 않게).
	root.hidden = true;
	openPlayer({
		slides: state.deck.slides,
		images: imageMap(state.images),
		theme: state.deck.theme,
		index: Math.min(start, state.deck.slides.length - 1), // 묻는 사이에 서버에서 다시 읽어 장이 줄었을 수 있다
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

// 테마: 전체보기에서 고른다. 덱 하나에 하나라서 모든 장이 함께 바뀐다(목록과 고르기 창은 deck-theme.js).
async function changeTheme() {
	const theme = await openThemePicker(state.deck);
	if (theme === null) {
		return;
	}
	state.deck.theme = theme;
	render();
	mutate((etag) => api.changeTheme(etag, theme));
}

function editLink() {
	return `${location.origin}/e#${state.token}`;
}

function shareLink(shareToken) {
	return `${location.origin}/p/${shareToken}`;
}

async function openExport() {
	const shareToken = findDeck(state.token)?.shareToken;
	const dialogClosed = openDialog({
		title: '내보내기',
		sheet: true,
		body: [
			h('div', { class: 'dialog__list' }, [
				shareLinkButton(shareToken),
				button({ icon: 'file', label: 'PDF', note: '지금 내용으로 만들어요', class: 'button--wide', onclick: (event) => closeDialog(event, 'pdf') }),
				button({ icon: 'copy', label: '편집 링크 복사', class: 'button--wide', onclick: (event) => copyLink(editLink(), '편집 링크', event.currentTarget) }),
				button({ icon: 'refresh', label: '편집 링크 새로 만들기', class: 'button--wide', onclick: (event) => closeDialog(event, 'rotate') }),
			]),
		],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	if (shareToken) {
		dropDeadShareLink(state.token, shareToken);
	}
	const answer = await dialogClosed;
	if (answer === 'rotate') {
		await rotateEditLink();
	}
	else if (answer === 'share') {
		await createShareLink();
	}
	else if (answer === 'pdf') {
		await exportPdf();
	}
}

// ── 공유 링크: 복사하거나 새로 만든다 ──
// 공유 토큰 원문은 그것을 만든 응답에만 들어 있다(서버에는 해시만 있다). 이 기기가 기억하면 복사, 모르면 새로 만들기다.

function shareLinkButton(shareToken) {
	const { action, label, note } = shareLinkChoice(shareToken);
	return button({
		icon: 'link',
		label,
		note,
		class: 'button--wide',
		'data-share-link': true,
		onclick: action === 'copy' ? () => copyLink(shareLink(shareToken), '공유 링크') : (event) => closeDialog(event, 'share'),
	});
}

// 다른 기기에서 공유 링크를 새로 만들었으면 이 기기가 기억한 링크는 끊겼다(서버는 404). 그때는 잊고 버튼을 "새로 만들기"로 바꾼다.
// 창은 이 확인을 기다리지 않고 먼저 연다. 확인은 왕복 한 번이고, 그 사이에는 기억한 링크의 복사 버튼이 보인다.
async function dropDeadShareLink(editToken, shareToken) {
	try {
		await getSharedDeck(shareToken);
	}
	catch (error) {
		if (!isDeadShareLink(error)) {
			return; // 연결이 끊겼거나 서버가 답하지 못했다. 살아 있는지 모르므로 그대로 둔다.
		}
		forgetShareToken(editToken);
		const shown = document.querySelector('dialog [data-share-link]');
		if (shown) {
			// 키보드로 쓰는 사람이 자리를 잃지 않게, 바뀐 버튼에 포커스를 넘긴다.
			const hadFocus = shown === document.activeElement;
			const next = toDom(shareLinkButton(undefined));
			shown.replaceWith(next);
			if (hadFocus) {
				next.focus();
			}
		}
	}
}

// 만드는 요청이 가 있는 동안 또 만들면, 먼저 온 응답의 링크가 나중 요청으로 끊긴다.
let creatingShareLink = false;

// 공유 링크 새로 만들기: 서버가 저장된 해시를 바꾸는 순간 예전 공유 링크는 열리지 않는다.
// 편집 토큰과 덱 버전은 그대로라서, 보내는 중인 수정을 기다리지 않는다.
async function createShareLink() {
	if (creatingShareLink) {
		toast('공유 링크를 만들고 있어요.');
		return;
	}
	const confirmed = await confirmDialog({
		title: '공유 링크를 새로 만들까요?',
		message: '이 기기는 지금의 공유 링크를 몰라서 새로 만들어야 해요. 지금까지의 공유 링크는 바로 열리지 않게 돼요.',
		okLabel: '새로 만들기',
		okIcon: 'refresh',
	});
	if (!confirmed || creatingShareLink) {
		return;
	}
	creatingShareLink = true;
	let created;
	try {
		({ data: created } = await api.rotateShareToken());
	}
	catch (error) {
		if (error instanceof ApiError && error.status === 401) {
			state.status = 'invalid-token';
			render();
			return;
		}
		toast(errorMessage(error));
		return;
	}
	finally {
		creatingShareLink = false;
	}
	rememberShareToken(state.token, created.shareToken);
	// 서버 응답을 기다린 뒤라 브라우저가 복사를 거절할 수 있다. 그때는 copyLink가 공유 창이나 직접 복사하는 창을 보여 준다.
	await copyLink(shareLink(created.shareToken), '새 공유 링크');
}

// ── PDF 내보내기: 누름 → 만드는 중 → 내려받기 ──
// PDF는 서버에 저장된 덱 버전으로 만들어진다. 그래서 보내는 중인 수정이 모두 끝난 뒤에 요청한다.
// 대화상자를 닫으면 조회를 멈춘다. 작업은 서버에서 계속되고, 다시 누르면 이어서 기다리거나 끝난 것을 바로 받는다.

// 내려받기 주소는 5분 뒤 만료된다. 만료가 이만큼 남지 않았으면 새 주소를 받는다.
const DOWNLOAD_MARGIN_MS = 15_000;

async function exportPdf() {
	const flow = { step: 'working', message: null, downloadUrl: null, expiresAt: 0 };
	let closed = false;
	const dialogClosed = openDialog({
		title: 'PDF로 내보내기',
		sheet: true,
		body: [h('div', { 'data-pdf-export': true })],
		actions: [{ label: '닫기', value: 'close', icon: 'close' }],
	});
	const host = document.querySelector('dialog [data-pdf-export]');
	dialogClosed.then(() => {
		closed = true;
	});

	const draw = () => {
		if (closed) {
			return;
		}
		// 다시 그리면 버튼도 새로 만들어진다. 키보드로 쓰는 사람이 자리를 잃지 않게 새 버튼에 포커스를 준다.
		const hadFocus = host.contains(document.activeElement);
		mount(host, pdfExportView(flow, { retry: make, download }));
		if (hadFocus) {
			host.querySelector('[data-key]')?.focus();
		}
	};

	async function make() {
		flow.step = 'working';
		draw();
		try {
			await savesSettled();
			const job = await makePdf(api, { stopped: () => closed });
			if (job === null) {
				flow.step = 'failed';
				flow.message = '아직 만들고 있어요. 잠시 뒤에 다시 눌러 주세요.';
			}
			else if (job.status === 'READY') {
				flow.step = 'ready';
				flow.downloadUrl = job.downloadUrl;
				flow.expiresAt = Date.parse(job.downloadUrlExpiresAt);
			}
			else {
				flow.step = 'failed';
				flow.message = pdfFailureMessage(job.failureReason);
			}
		}
		catch (error) {
			if (error instanceof ApiError && error.status === 401) {
				state.status = 'invalid-token';
				render();
			}
			flow.step = 'failed';
			flow.message = pdfErrorMessage(error);
		}
		draw();
	}

	// 대화상자를 오래 열어 두어 주소가 만료됐으면, 그 주소로 가지 않고 새 주소를 받는다(같은 버전이라 바로 온다).
	function download(event) {
		if (Date.now() > flow.expiresAt - DOWNLOAD_MARGIN_MS) {
			event.preventDefault();
			make();
		}
	}

	make();
	await dialogClosed;
}

// 줄 선 수정 요청이 모두 끝날 때까지 기다린다. 기다리는 동안 새 요청이 줄에 서면 그것까지 기다린다.
async function savesSettled() {
	let settled;
	do {
		settled = queue;
		await settled;
	} while (settled !== queue);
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

	return h('div', {}, [
		topbar({
			title: deck.title,
			layout: deck.slides[index].layout,
			// 전체보기는 장 하나를 보는 화면이 아니라서 레이아웃을 바꾸지 않는다.
			changeable: screen !== 'overview' && layoutChangeable(deck.slides[index].layout),
		}, { rename: renameDeck, changeLayout: openLayoutChange, openExport }),
		screen === 'slide' && pickingTopbar(),
		screen === 'overview'
			? overview(deck, index, movingId)
			: stageView({ slides: deck.slides, index }, drawing(), { pickEmphasis: () => startPicking(), polish: openPolish }),
		// 자주 쓰는 기능은 엄지가 닿는 아래에, 숨은 메뉴 없이 글자를 붙여 둔다.
		h('nav', { class: 'bottombar', 'data-mode': 'edit' }, [
			button({ icon: 'grid', label: '전체보기', 'aria-pressed': String(screen === 'overview'), onclick: openOverview }),
			button({ icon: 'plus', label: '새 장', onclick: openLayoutPicker }),
			button({ icon: 'image', label: '이미지', onclick: () => openImagePanel() }),
			button({ icon: 'play', label: '재생', onclick: play }),
		]),
		screen === 'slide' && pickingBottombar({ cancel: () => endPicking(false), paintAll, done: () => endPicking(true) }),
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
			!moving && button({ icon: 'theme', label: '테마', onclick: changeTheme }),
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
	// 강조를 고르는 동안에는 글자 고치기, 이미지 패널, 추가 버튼을 열지 않는다. 위아래 버튼은 각자 듣는다.
	if (state.picking) {
		return;
	}
	// 슬라이드 위의 글자 칸 → 그 자리에서 고친다
	const slot = event.target.closest('.stage__slide [data-field]');
	if (slot && !slot.querySelector('.slot-input')) {
		startEditing(slot);
		return;
	}
	// 슬라이드 위의 이미지 칸 → 그 칸에 넣을 사진을 고른다
	const imageSlot = event.target.closest('.stage__slide [data-image]');
	if (imageSlot) {
		openImagePanel({ field: imageSlot.dataset.image });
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
	// 전체보기의 썸네일 → 그 장으로 간다. 길게 눌러 메뉴를 연 손가락이 떼어질 때의 click은 onLongPress가 삼킨다.
	const thumb = event.target.closest('.thumb[data-slide-id]');
	if (thumb) {
		goToSlide(Number(thumb.dataset.slideId));
	}
});

// 전체보기의 썸네일을 길게 누르면(마우스는 오른쪽 버튼) 옮기기·삭제 메뉴를 연다. 옮기는 중의 썸네일은 disabled라 듣지 않는다.
onLongPress(root, '.thumb[data-slide-id]', (thumb) => openSlideActions(Number(thumb.dataset.slideId)));

// 슬라이드의 글자를 길게 누르면 그 단어부터 강조를 고른다. 글자를 고치는 중인 칸은 듣지 않는다(입력 칸의 붙여넣기 메뉴가 떠야 한다).
// 확대해 보는 중의 한 손가락은 화면을 옮기는 데 쓰인다.
onLongPress(root, '.stage__slide [data-emphasis]:not(:has(.slot-input))', (slot, press) => {
	if (state.picking === null && !zoomedIn()) {
		startPicking(press);
	}
});

// 한 장 편집에서 슬라이드를 가로로 밀면 옆 장으로 간다(swipe.js). 첫 장과 마지막 장에서는 그대로다.
// 글자를 고치는 중에는 넘기지 않는다. 입력 칸 위에서 움직이는 손가락은 커서를 옮기거나 글자를 고르는 중이다.
// 화면을 확대해 보는 중에도 넘기지 않는다. 그동안에는 한 손가락이 확대한 화면을 옮긴다(app.css .is-zoomed).
// 강조를 고르는 중에도 넘기지 않는다. 길게 눌러 그은 손가락은 누를 때는 고르는 중이 아니었으므로 뗄 때 한 번 더 본다.
onSwipe(root, '.stage', {
	enabled: () => !root.querySelector('.slot-input') && !zoomedIn() && !state.picking,
	swipe: (direction) => {
		if (state.picking) {
			return;
		}
		const from = turner.target(state.index);
		const index = stepIndex(from, direction, state.deck.slides.length);
		if (index !== from) {
			turner.turn(index, direction);
		}
	},
});
window.visualViewport?.addEventListener('resize', () => root.classList.toggle('is-zoomed', zoomedIn()));

// 손잡이의 자리는 화면에서 잰 값이다. 글자의 자리가 달라지면 다시 맞춘다.
window.addEventListener('resize', () => picker.place());
document.fonts?.ready.then(() => picker.place());

document.addEventListener('keydown', (event) => {
	if (event.key === 'Escape' && state.picking) {
		event.preventDefault();
		endPicking(false);
	}
});

root.addEventListener('keydown', (event) => {
	if (state.picking) {
		return;
	}
	if (event.key === 'Enter' && event.target.matches('.stage__slide [data-field]')) {
		event.preventDefault();
		startEditing(event.target);
	}
	else if ((event.key === 'Enter' || event.key === ' ') && event.target.matches('.stage__slide [data-image]')) {
		event.preventDefault();
		openImagePanel({ field: event.target.dataset.image });
	}
});

// 다른 앱에 갔다가 돌아오면, 처리 중이던 이미지의 결과를 다시 읽는다(화면이 가려진 동안에는 조회가 느려지거나 멈춘다).
document.addEventListener('visibilitychange', () => {
	if (document.visibilityState === 'visible' && state.status === 'ready' && state.images.some((image) => image.status === 'PROCESSING')) {
		refreshImages();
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
