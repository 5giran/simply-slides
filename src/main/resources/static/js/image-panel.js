// 이미지 패널(편집 화면에서 아래에서 올라오는 판)의 내용: 출처 버튼 + 이 덱에서 쓴 이미지.
// [무료 소재]를 켜면 "이 덱에서 쓴 이미지" 자리에 검색이 온다. 검색의 내용은 stock-photos.js가 그린다.
// 지금 칸에 사진이 있으면 표시 방식(채우기 ↔ 전체 보이기), 보일 위치(미리보기의 사진을 끌어서), 사진 빼기도 여기서 한다.
// 끄는 것을 듣고 좌표를 계산하는 일은 image-move.js가 한다. 여기는 끌 수 있는 미리보기와 그 안의 칸에 표시만 붙인다.
// 사진을 길게 누르면 덱에서 지운다(전체보기에서 슬라이드를 지우는 것과 같은 조작). 길게 누르기를 듣는 일은 edit.js가 한다.
// 순수 함수만 있다(상태 → 트리). 상태를 바꾸고 서버와 이야기하는 일은 edit.js가 한다.

import { h } from './dom.js';
import { SLOT_RATIOS, imageMap, imageRatio, imageSources, safeColor, shownCrop } from './image-fit.js';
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
 * @param actions { upload(), toggleStock(), pick(event, imageId), selectField(field), setFit(fit), resetCrop(), remove() }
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
		slot && !stockOpen && adjustment(slide, kind, slot, field, byId, cropTarget({ slide, field, images }) !== null, theme, actions),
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

/**
 * 지금 칸의 사진을 끌어 옮길 수 있으면 그 계산에 쓸 값, 아니면 null(image-move.js onPhotoMove의 current).
 * 끌 수 있는 칸: 그릴 수 있는 사진(READY, 가로세로를 앎)이 채우기로 들어 있는 칸. 구성원 사진은 항상 채우기다.
 *
 * @returns { crop: 지금 보이는 영역, ratio: 이미지의 비율, slotRatio: 칸의 비율 }
 */
export function cropTarget({ slide, field, images }) {
	const kind = slide ? imageSlotKind(slide.layout) : null;
	const slot = kind && field ? getField(slide.content, field) ?? null : null;
	const image = slot ? imageMap(images).get(slot.imageId) : null;
	const ratio = imageRatio(image);
	if (ratio === null || imageSources(image, kind) === null || (slot.fit === 'CONTAIN' && kind !== 'member')) {
		return null;
	}
	return { crop: shownCrop(slot.crop, ratio, SLOT_RATIOS[kind]), ratio, slotRatio: SLOT_RATIOS[kind] };
}

// 지금 칸의 사진: 미리보기(같은 그리기 모듈) + 표시 방식 + 처음 위치로 + 빼기.
function adjustment(slide, kind, slot, field, byId, movable, theme, actions) {
	const contain = slot.fit === 'CONTAIN' && kind !== 'member';
	const removable = !imageRequired(slide.layout);
	const preview = slideTree(slide, { images: byId, theme });
	return h('div', { class: 'image-panel__group' }, [
		// 판이 슬라이드를 가리므로, 고친 결과를 여기서 바로 보여 준다.
		// 끌 수 있으면 미리보기 전체가 끄는 곳이다(구성원 사진은 미리보기에서 작아서 그 위에 두 손가락을 올릴 수 없다).
		movable
			? h('div', {
				class: 'image-panel__preview image-panel__preview--movable',
				role: 'group',
				'aria-label': '사진의 보일 위치. 방향키로 옮기고 +와 -로 확대·축소해요.',
				'aria-keyshortcuts': 'ArrowLeft ArrowRight ArrowUp ArrowDown + -',
				tabindex: '0',
				'data-key': 'crop',
				'data-crop-surface': true,
			}, [markCropTarget(preview, field)])
			: h('div', { class: 'image-panel__preview', 'aria-hidden': 'true' }, [preview]),
		// 숨은 조작(끌기, 벌리기)은 글자로 알려 준다.
		movable && h('p', { class: 'image-panel__label' }, ['미리보기의 사진을 끌어 옮기고, 두 손가락으로 벌려 확대할 수 있어요.']),
		// 구성원 사진은 채우기 고정이라 표시 방식을 고르지 않는다.
		kind !== 'member' && h('div', { class: 'button-row', role: 'group', 'aria-label': '표시 방식' }, [
			button({ icon: 'cover', label: '채우기', 'aria-pressed': String(!contain), 'data-key': 'fit-cover', onclick: () => actions.setFit('COVER') }),
			button({ icon: 'contain', label: '전체 보이기', 'aria-pressed': String(contain), 'data-key': 'fit-contain', onclick: () => actions.setFit('CONTAIN') }),
		]),
		(movable || removable) && h('div', { class: 'button-row' }, [
			// 넣었을 때의 모습(가운데, 확대 없음)으로. 손으로는 정확히 되돌리기 어렵다. 저장된 영역이 없으면 이미 그 모습이다.
			movable && button({ icon: 'refresh', label: '처음 위치로', disabled: !slot.crop, 'data-key': 'crop-reset', onclick: actions.resetCrop }),
			// 필수 칸의 사진은 바꿀 수만 있다. 사진은 덱에 남으므로 삭제(빨강)가 아니다.
			removable && button({ icon: 'close', label: '사진 빼기', 'data-key': 'remove', onclick: actions.remove }),
		]),
	]);
}

// 미리보기에서 지금 고르는 이미지 칸에 표시(data-crop-target)를 붙인 새 트리.
// 미리보기는 편집용 표시 없이 그리므로 칸의 경로가 없다. 몇 번째 이미지 칸인지로 찾는다(구성원 페이지는 사람 순서대로 한 칸씩이다).
function markCropTarget(tree, field) {
	const index = field === 'image' ? 0 : Number(field.split('.')[1]);
	let seen = 0;
	const mark = (node) => {
		if (typeof node === 'string') {
			return node;
		}
		if ((node.attrs.class ?? '').split(' ').includes('image-slot')) {
			return seen++ === index ? { ...node, attrs: { ...node.attrs, 'data-crop-target': true } } : node;
		}
		return { ...node, children: node.children.map(mark) };
	};
	return mark(tree);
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
