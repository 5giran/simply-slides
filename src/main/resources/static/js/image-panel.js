// 이미지 패널(편집 화면에서 아래에서 올라오는 판)의 내용: 출처 버튼 + 이 덱에서 쓴 이미지.
// [무료 소재]를 켜면 "이 덱에서 쓴 이미지" 자리에 검색이 온다. 검색의 내용은 stock-photos.js가 그린다.
// 지금 칸에 사진이 있으면 표시 방식(채우기 ↔ 전체 보이기), 보일 위치(기준점 버튼 3개), 사진 빼기도 여기서 한다.
// 사진을 길게 누르면 덱에서 지운다(전체보기에서 슬라이드를 지우는 것과 같은 조작). 길게 누르기를 듣는 일은 edit.js가 한다.
// 순수 함수만 있다(상태 → 트리). 상태를 바꾸고 서버와 이야기하는 일은 edit.js가 한다.

import { h } from './dom.js';
import { ANCHORS, SLOT_RATIOS, anchorOf, cropAxis, imageMap, imageRatio, imageSources, safeColor } from './image-fit.js';
import { failureMessage } from './image-upload.js';
import { getField, imageRequired, imageSlotKind, usedImageIds } from './slide-content.js';
import { markLoaded, slideTree } from './slide-render.js';
import { button } from './ui.js';

// 올리는 중인 파일의 단계 → 칸에 보여 줄 글자.
const UPLOAD_STEPS = {
	queued: '대기 중', // 한 장씩 올리므로 앞 파일이 끝나기를 기다린다
	preparing: '줄이는 중',
	uploading: '올리는 중',
	waiting: '순서를 기다리는 중', // 서버의 대기열이 차서 완료 알림을 다시 보내려고 기다린다
};

// 기준점 버튼의 이름과 아이콘. 이미지가 칸보다 옆으로 길면 좌우, 위아래로 길면 위아래로 민다.
const ANCHOR_BUTTONS = {
	x: { start: ['왼쪽', 'anchor-left'], center: ['가운데', 'anchor-center-x'], end: ['오른쪽', 'anchor-right'] },
	y: { start: ['위', 'anchor-top'], center: ['가운데', 'anchor-center-y'], end: ['아래', 'anchor-bottom'] },
};

/**
 * 처리 결과 조회의 응답을 목록에 반영한 새 목록.
 * 응답의 id가 요청한 ID와 다르면(같은 덱에 같은 사진을 다시 올려 먼저 있던 이미지로 합쳐짐) 요청한 ID의 줄은 없앤다.
 * 그래서 같은 사진은 목록에 한 번만 남는다.
 *
 * @param requestedId 조회에 쓴 ID
 * @param image 응답의 이미지
 */
export function upsertImage(images, requestedId, image) {
	const rest = images.filter((candidate) => candidate.id !== requestedId || candidate.id === image.id);
	return rest.some((candidate) => candidate.id === image.id)
		? rest.map((candidate) => (candidate.id === image.id ? image : candidate))
		: [...rest, image];
}

/**
 * 패널에 보여 줄 것을 고른다.
 *
 * @param images 이 덱의 이미지(올린 순서)
 * @param uploads 이번에 올리는 중인 파일 [{ key, step: 'queued' | 'preparing' | 'uploading' | 'waiting' | 'failed', message }]
 * @param failures 이번에 화면을 연 뒤에 실패한 이미지의 ID(Set)
 * @returns { tiles, notices }
 *   - tiles: 격자의 칸. 새로 올린 것이 앞이다. 올리는 중 → 처리 중 → 쓸 수 있는 사진
 *   - notices: 실패 문장들. 실패한 것은 격자에 넣지 않는다(슬라이드에 넣을 수 없다)
 *
 * 주소만 받고 올리지 않은 이미지(UPLOADING)는 서버 목록에 남아 있어도 보여 주지 않는다.
 * 예전에 실패한 이미지도 보여 주지 않는다. 실패는 그때 한 번 문장으로 알렸고, 패널을 닫을 때 화면이 지운다(unusedFailures).
 */
export function panelItems(images, uploads, failures) {
	const newestFirst = [...images].reverse();
	return {
		tiles: [
			...[...uploads].reverse().filter((upload) => upload.step !== 'failed').map((upload) => ({ key: `upload-${upload.key}`, text: UPLOAD_STEPS[upload.step] })),
			...newestFirst.filter((image) => image.status === 'PROCESSING').map((image) => ({ key: `image-${image.id}`, text: '처리 중' })),
			...newestFirst.filter((image) => imageSources(image, 'cover') !== null).map((image) => ({ key: `image-${image.id}`, image })),
		],
		notices: [
			...uploads.filter((upload) => upload.step === 'failed').map((upload) => upload.message),
			...images.filter((image) => image.status === 'FAILED' && failures.has(image.id)).map((image) => failureMessage(image.failureReason)),
		],
	};
}

/**
 * 이 이미지를 쓰는 장의 번호들(1부터, 순서대로). 쓰는 장이 있으면 지울 수 없다(서버는 409 IMAGE_IN_USE).
 * 화면은 지우기를 보내기 전에 이것으로 어느 장에서 쓰는지 알려 준다. 최종 판단은 서버가 한다.
 */
export function slidesUsingImage(slides, imageId) {
	return slides.filter((slide) => usedImageIds(slide.content).includes(imageId)).map((slide) => slide.position + 1);
}

/**
 * 조용히 지워도 되는 이미지의 ID: 실패했고(FAILED) 어느 장도 쓰지 않는 것.
 * 실패한 이미지는 슬라이드에 넣을 수 없는데 덱에 남아 이미지 수 상한을 차지한다.
 */
export function unusedFailures(images, slides) {
	const used = new Set(slides.flatMap((slide) => usedImageIds(slide.content)));
	return images.filter((image) => image.status === 'FAILED' && !used.has(image.id)).map((image) => image.id);
}

/**
 * 패널의 내용(트리).
 *
 * @param model.slide 사진을 넣을 슬라이드. 새 장에 넣을 사진을 고르는 중이면 null
 * @param model.field 사진을 넣을 칸의 경로('image', 'members.1.image'). 이 장에 이미지 칸이 없으면 null(고른 사진으로 새 사진 꽉 장을 만든다)
 * @param model.creating 새 장에 넣을 사진을 고르는 중이면 그 레이아웃의 이름
 * @param model.changing 레이아웃을 바꾸려고 사진을 고르는 중이면 바뀔 레이아웃의 이름
 * @param model.images, model.uploads, model.failures panelItems와 같다
 * @param model.theme 덱의 테마 이름. 지금 칸의 미리보기를 그 테마로 그린다
 * @param model.stockOpen 무료 소재 검색을 보는 중인가. 그동안에는 지금 칸의 조정과 이 덱의 이미지를 접어 둔다
 *   (검색 결과가 들어갈 자리를 비운다). 출처 버튼은 그대로 있어서 올리기와 이 덱의 이미지로 언제든 돌아간다
 * @param actions { upload(), toggleStock(), pick(event, imageId), selectField(field), setFit(fit), setAnchor(anchor), remove() }
 */
export function imagePanelView({ slide = null, field = null, creating = null, changing = null, images, uploads, failures, theme = null, stockOpen = false }, actions) {
	const byId = imageMap(images);
	const kind = slide ? imageSlotKind(slide.layout) : null;
	const slot = slide && field ? getField(slide.content, field) ?? null : null;
	const { tiles, notices } = panelItems(images, uploads, failures);
	return h('div', { class: 'image-panel__body' }, [
		creating && h('p', { class: 'dialog__text' }, [`${creating} 장에 넣을 사진을 골라 주세요. 고르면 새 장이 만들어져요.`]),
		changing && h('p', { class: 'dialog__text' }, [`${changing} 레이아웃으로 바꾸려면 사진이 필요해요. 고르면 그 사진으로 바뀌어요.`]),
		// 사진 칸이 없는 장: 고른 사진으로 사진 꽉 장을 바로 뒤에 만든다(deck-ops.js photoSlideAfter). 무료 소재를 보는 중에도 보인다.
		slide && kind === null && h('p', { class: 'dialog__text' }, ['이 장에는 사진 칸이 없어요. 사진을 고르면 바로 뒤에 사진 꽉 장이 만들어져요.']),
		kind === 'member' && memberButtons(slide, field, actions),
		slot && !stockOpen && adjustment(slide, kind, slot, byId, theme, actions),
		h('div', { class: 'button-row' }, [
			button({ icon: 'upload', label: '사진 올리기', kind: 'primary', 'data-key': 'upload', onclick: actions.upload }),
			// 켜고 끄는 버튼이다(아래 막대의 [전체보기]와 같은 방식). 켜면 아래가 검색으로 바뀌고, 다시 누르면 이 덱의 이미지로 돌아온다.
			button({ icon: 'search', label: '무료 소재', 'aria-pressed': String(stockOpen), 'data-key': 'stock', onclick: actions.toggleStock }),
		]),
		...(stockOpen ? [] : library(tiles, notices, slot, actions)),
	]);
}

// 이 덱에서 쓴 이미지: 실패 문장 + 격자.
function library(tiles, notices, slot, actions) {
	return [
		notices.length > 0 && h('ul', { class: 'image-notices' }, notices.map((message) => h('li', { class: 'image-notice' }, [message]))),
		h('h2', { class: 'dialog__subtitle' }, ['이 덱에서 쓴 이미지']),
		// 숨은 조작(길게 누르기)은 글자로 알려 준다. 지울 수 있는 사진이 있을 때만 보인다.
		tiles.some((tile) => tile.image) && h('p', { class: 'image-panel__label' }, ['사진을 길게 누르면 지울 수 있어요.']),
		tiles.length === 0
			? h('p', { class: 'empty' }, ['아직 올린 사진이 없어요.'])
			: h('ul', { class: 'image-grid' }, tiles.map((tile) => h('li', {}, [tile.image ? imageTile(tile, slot, actions) : statusTile(tile)]))),
	];
}

// 구성원 페이지: 누구의 사진인지 고른다.
function memberButtons(slide, field, actions) {
	const members = slide.content.members ?? [];
	return h('div', { class: 'image-panel__group', role: 'group', 'aria-label': '누구의 사진인가요?' }, [
		h('p', { class: 'image-panel__label' }, ['누구의 사진인가요?']),
		h('div', { class: 'button-row button-row--wrap' }, members.map((member, index) => {
			const path = `members.${index}.image`;
			return button({
				icon: 'image',
				label: member?.name ?? `${index + 1}번째`,
				'aria-pressed': String(path === field),
				'data-key': `member-${index}`,
				onclick: () => actions.selectField(path),
			});
		})),
	]);
}

// 지금 칸의 사진: 미리보기(같은 그리기 모듈) + 표시 방식 + 보일 위치 + 빼기.
function adjustment(slide, kind, slot, byId, theme, actions) {
	const ratio = imageRatio(byId.get(slot.imageId));
	const contain = slot.fit === 'CONTAIN' && kind !== 'member';
	const axis = ratio === null || contain ? null : cropAxis(ratio, SLOT_RATIOS[kind]);
	const anchor = axis && anchorOf(slot.crop, ratio, SLOT_RATIOS[kind]);
	return h('div', { class: 'image-panel__group' }, [
		// 판이 슬라이드를 가리므로, 고친 결과를 여기서 바로 보여 준다.
		h('div', { class: 'image-panel__preview', 'aria-hidden': 'true' }, [slideTree(slide, { images: byId, theme })]),
		// 구성원 사진은 채우기 고정이라 표시 방식을 고르지 않는다.
		kind !== 'member' && h('div', { class: 'button-row', role: 'group', 'aria-label': '표시 방식' }, [
			button({ icon: 'cover', label: '채우기', 'aria-pressed': String(!contain), 'data-key': 'fit-cover', onclick: () => actions.setFit('COVER') }),
			button({ icon: 'contain', label: '전체 보이기', 'aria-pressed': String(contain), 'data-key': 'fit-contain', onclick: () => actions.setFit('CONTAIN') }),
		]),
		// 잘리는 곳이 있을 때만 어느 쪽을 보일지 고른다.
		axis && h('div', { class: 'button-row', role: 'group', 'aria-label': '보일 위치' }, ANCHORS.map((name) => {
			const [label, iconName] = ANCHOR_BUTTONS[axis][name];
			return button({ icon: iconName, label, 'aria-pressed': String(anchor === name), 'data-key': `anchor-${name}`, onclick: () => actions.setAnchor(name) });
		})),
		// 필수 칸의 사진은 바꿀 수만 있다. 사진은 덱에 남으므로 삭제(빨강)가 아니다.
		!imageRequired(slide.layout) && button({ icon: 'close', label: '사진 빼기', class: 'button--wide', 'data-key': 'remove', onclick: actions.remove }),
	]);
}

// 쓸 수 있는 사진 한 장. 누르면 지금 칸에 들어간다(칸이 없는 장이면 새 사진 꽉 장이 된다). 지금 칸에 든 사진에는 표시를 한다.
// 길게 누르면(키보드는 Delete) 지운다. 어느 이미지인지는 data-image-id로 찾는다.
function imageTile({ key, image }, slot, actions) {
	const sources = imageSources(image, 'cover', 33); // 3열 격자: 화면 폭의 1/3
	const color = safeColor(image.dominantColor);
	return h('button', {
		type: 'button',
		class: 'image-tile',
		'aria-label': '이 사진 넣기',
		'aria-pressed': String(slot?.imageId === image.id),
		'data-key': key,
		'data-image-id': String(image.id),
		'aria-keyshortcuts': 'Delete',
		onclick: (event) => actions.pick(event, image.id),
	}, [
		h('img', {
			class: 'image-tile__img',
			alt: '',
			sizes: sources.sizes,
			srcset: sources.srcset,
			src: sources.src,
			loading: 'lazy',
			decoding: 'async',
			draggable: 'false',
			onload: markLoaded,
			cssVars: color ? { '--image-color': color } : {},
		}),
	]);
}

// 아직 쓸 수 없는 사진(올리는 중, 처리 중). 누를 수 없다.
function statusTile({ text }) {
	return h('div', { class: 'image-tile image-tile--status', role: 'status' }, [text]);
}
