// 슬라이드 내용(content)을 다루는 순수 함수들. 원래 내용은 바꾸지 않고 새 내용을 돌려준다.
// 여기의 개수 검사는 안내용이다. 규칙의 최종 판단은 서버(LayoutRules)가 한다.

import { emphasisFields, movedRange } from './emphasis.js';

// 서버의 LayoutRules.MAX_TEAM_MEMBERS와 같은 값. 화면은 7명째를 보내기 전에 "다음 장에 이어 만들까요?"를 묻는다.
export const MAX_TEAM_MEMBERS = 6;

/**
 * 레이아웃 고르기에 나오는 것(docs/spec.md "화면"): 강조 레이아웃 4개 + 구성원·목차. 표지는 덱마다 고정이라 없다.
 * - first: 만들 때 먼저 받는 필수 칸의 이름
 * - needsImage: 사진이 필수인 레이아웃. 사진을 고른 뒤에 슬라이드를 만든다(서버가 사진 없는 저장을 400으로 거절한다)
 * - sample: 고르기 화면의 미리보기에 그릴 내용
 */
export const LAYOUT_CHOICES = [
	{ layout: 'STATEMENT', group: 'emphasis', name: '한 문장', first: '강조할 문장', multiline: true, sample: { text: '한 장에 하나만' } },
	{ layout: 'FULL_PHOTO', group: 'emphasis', name: '사진 꽉', needsImage: true, sample: {} },
	{ layout: 'PHOTO_TEXT', group: 'emphasis', name: '사진+글', first: '강조할 글', multiline: true, needsImage: true, sample: { text: '글' } },
	{ layout: 'BIG_NUMBER', group: 'emphasis', name: '큰 숫자', first: '강조할 숫자', sample: { number: '87%', description: '설명' } },
	{ layout: 'TEAM', group: 'structure', name: '구성원', first: '첫 구성원의 이름', sample: { members: [{ name: '이름' }, { name: '이름' }, { name: '이름' }] } },
	{ layout: 'AGENDA', group: 'structure', name: '목차', first: '첫 항목', sample: { items: ['배경', '문제', '해결'] } },
];

const LAYOUT_NAMES = {
	FRONT_COVER: '앞표지',
	BACK_COVER: '뒷표지',
	...Object.fromEntries(LAYOUT_CHOICES.map((choice) => [choice.layout, choice.name])),
};

export function layoutName(layout) {
	return LAYOUT_NAMES[layout] ?? layout;
}

/**
 * 새 슬라이드의 내용: 레이아웃의 필수 칸만 채운 모양.
 *
 * @param text 필수 글자 칸의 값(사진 꽉에는 없다)
 * @param image 사진이 필수인 레이아웃의 이미지 칸({ imageId })
 */
export function newContent(layout, text, image) {
	switch (layout) {
		case 'STATEMENT': return { text };
		case 'FULL_PHOTO': return { image };
		case 'PHOTO_TEXT': return { image, text };
		case 'BIG_NUMBER': return { number: text };
		case 'TEAM': return { members: [{ name: text }] };
		case 'AGENDA': return { items: [text] };
		default: throw new Error(`화면에서 새로 만들 수 없는 레이아웃: ${layout}`);
	}
}

/** 칸의 값. path는 slide-render.js가 data-field에 적는 것과 같다(예: title, items.2, members.0.name). */
export function getField(content, path) {
	return path.split('.').reduce((value, key) => value?.[key], content);
}

/**
 * 칸 하나를 바꾼 새 내용.
 * - 선택 칸을 비우면 그 칸을 뺀다.
 * - 구성원의 이름이나 목차 항목을 비우면 그 사람·항목을 뺀다. 마지막 하나는 빼지 않는다.
 * - 필수 칸을 비우면 빈 값 그대로 둔다. 서버가 400과 이유를 돌려준다.
 * - 강조한 칸의 글을 고치면 강조가 따라간다. 강조한 글자가 모두 사라지면 값을 뺀다(글 전체가 강조가 된다).
 */
export function setField(content, path, value) {
	const blank = value.trim() === '';
	const [key, index, memberKey] = path.split('.');

	if (key === 'items') {
		const items = [...(content.items ?? [])];
		if (blank && items.length > 1) {
			items.splice(Number(index), 1);
		}
		else {
			items[Number(index)] = value;
		}
		return { ...content, items };
	}

	if (key === 'members') {
		const members = [...(content.members ?? [])];
		if (memberKey === 'name' && blank && members.length > 1) {
			members.splice(Number(index), 1);
		}
		else {
			members[Number(index)] = withField(members[Number(index)] ?? {}, memberKey, value, memberKey === 'name');
		}
		return { ...content, members };
	}

	return withField(followEmphasis(content, key, value), key, value, REQUIRED_FIELDS.has(key));
}

function followEmphasis(content, key, value) {
	const { emphasis, ...rest } = content;
	if (emphasis?.field !== key) {
		return content;
	}
	const range = movedRange(content[key], value, emphasis);
	return range ? { ...content, emphasis: { field: key, ...range } } : rest;
}

// 레이아웃의 필수 글자 칸 이름(서버 LayoutRules와 같다). 나머지 글자 칸은 선택이다.
const REQUIRED_FIELDS = new Set(['title', 'message', 'text', 'number']);

function withField(object, key, value, required) {
	if (value.trim() === '' && !required) {
		const { [key]: removed, ...rest } = object;
		return rest;
	}
	return { ...object, [key]: value };
}

/** 구성원을 한 명 더한 새 내용. 이미 6명이면 null(화면이 다음 장에 이어 만들지 묻는다). */
export function addTeamMember(content, name) {
	const members = content.members ?? [];
	if (members.length >= MAX_TEAM_MEMBERS) {
		return null;
	}
	return { ...content, members: [...members, { name }] };
}

export function addAgendaItem(content, text) {
	return { ...content, items: [...(content.items ?? []), text] };
}

// ── 레이아웃 바꾸기 ──

// 화면에서 서로 바꿀 수 있는 레이아웃(강조 4종)의 칸. 글 칸은 화면에 보이는 순서대로 [칸 이름, 확인 창에 쓸 이름]이다.
// 구성원·목차는 목록이라 여기에 없고, 표지의 레이아웃은 서버가 막는다(docs/spec.md "레이아웃 변경").
const CHANGEABLE = {
	STATEMENT: { texts: [['text', '문장']], image: false },
	FULL_PHOTO: { texts: [['caption', '캡션']], image: true },
	PHOTO_TEXT: { texts: [['text', '글']], image: true },
	BIG_NUMBER: { texts: [['number', '숫자'], ['description', '설명']], image: false },
};

/** 이 레이아웃의 장을 바꿀 수 있는 레이아웃들(LAYOUT_CHOICES의 항목). 바꿀 수 없는 레이아웃이면 빈 배열. */
export function layoutChangeTargets(layout) {
	if (!CHANGEABLE[layout]) {
		return [];
	}
	return LAYOUT_CHOICES.filter((choice) => CHANGEABLE[choice.layout] && choice.layout !== layout);
}

/**
 * 레이아웃을 바꿨을 때의 내용. 같은 종류의 칸끼리 옮기고 받을 칸이 없는 내용은 버린다.
 * - 글: 칸 순서대로 옮긴다(첫 글 칸 → 첫 글 칸). 빈 칸은 옮기지 않는다
 * - 강조: 강조한 글을 따라간다. 받은 칸에서 강조를 고를 수 없으면 빠진다
 * - 사진: 사진 칸으로 옮긴다. 표시 방식은 그대로 두고 보일 영역은 버린다(영역은 칸의 비율에 맞춰 만든 값이다)
 *
 * @returns { content, dropped, missing }
 *   - dropped: 내용이 있는데 받을 칸이 없어 버려지는 칸의 이름들. 화면이 바꾸기 전에 한 번 확인한다
 *   - missing.text: 바뀔 레이아웃의 필수 글 칸이 비어 있으면 그 칸의 이름, 아니면 null
 *   - missing.image: 바뀔 레이아웃에 사진이 필수인데 없는가
 *   모자란 칸은 화면이 받아서 setField·setImage로 채운 뒤에 보낸다. 빈 채로 보내면 서버가 400으로 거절한다.
 */
export function changeLayout(from, content, to) {
	const source = CHANGEABLE[from];
	const target = CHANGEABLE[to];
	if (!source || !target || from === to) {
		throw new Error(`화면에서 바꿀 수 없는 레이아웃: ${from} → ${to}`);
	}
	const changed = {};
	const dropped = [];

	source.texts.forEach(([key, name], order) => {
		const value = content[key];
		if (typeof value !== 'string' || value.trim() === '') {
			return;
		}
		const slot = target.texts[order];
		if (slot) {
			changed[slot[0]] = value;
			if (content.emphasis?.field === key && emphasisFields(to).includes(slot[0])) {
				changed.emphasis = { ...content.emphasis, field: slot[0] };
			}
		}
		else {
			dropped.push(name);
		}
	});

	const image = content.image;
	if (image && target.image) {
		changed.image = image.fit ? { imageId: image.imageId, fit: image.fit } : { imageId: image.imageId };
	}
	else if (image) {
		dropped.push('사진');
	}

	const missingText = target.texts.map(([key]) => key).find((key) => REQUIRED_FIELDS.has(key) && !(key in changed)) ?? null;
	return { content: changed, dropped, missing: { text: missingText, image: imageRequired(to) && !changed.image } };
}

/** 레이아웃을 바꾸면 버려지는 칸을 확인 창에 알리는 문장. 사진은 덱에 남고, 글은 되돌릴 수 없다. */
export function droppedMessage(dropped) {
	const texts = dropped.some((name) => name !== '사진');
	return [
		`새 레이아웃에 자리가 없어서 빠지는 칸: ${dropped.join(', ')}.`,
		texts && '빠진 글은 되돌릴 수 없어요.',
		dropped.includes('사진') && '사진은 "이 덱에서 쓴 이미지"에 남아요.',
	].filter(Boolean).join(' ');
}

// ── 이미지 칸 ──

// 레이아웃의 이미지 칸: 종류(image-fit.js SLOT_RATIOS의 키)와 필수 여부(docs/spec.md 레이아웃 표).
const IMAGE_SLOTS = {
	FRONT_COVER: { kind: 'cover', required: false },
	BACK_COVER: { kind: 'cover', required: false },
	TEAM: { kind: 'member', required: false },
	FULL_PHOTO: { kind: 'full-photo', required: true },
	PHOTO_TEXT: { kind: 'photo-text', required: true },
};

/** 이 레이아웃의 이미지 칸 종류. 이미지 칸이 없는 레이아웃이면 null. */
export function imageSlotKind(layout) {
	return IMAGE_SLOTS[layout]?.kind ?? null;
}

/** 사진이 필수인 레이아웃인가. 필수 칸의 사진은 바꿀 수만 있고 뺄 수 없다. */
export function imageRequired(layout) {
	return IMAGE_SLOTS[layout]?.required ?? false;
}

/**
 * [이미지] 버튼을 눌렀을 때 사진이 들어갈 칸의 경로(getField·setImage에 쓰는 것과 같다).
 * 구성원 페이지는 아직 사진이 없는 첫 사람, 모두 있으면 첫 사람이다. 이미지 칸이 없는 레이아웃이면 null.
 */
export function defaultImageField(layout, content) {
	const kind = imageSlotKind(layout);
	if (kind === null) {
		return null;
	}
	if (kind !== 'member') {
		return 'image';
	}
	const members = content.members ?? [];
	const empty = members.findIndex((member) => !member?.image);
	return members.length === 0 ? null : `members.${empty === -1 ? 0 : empty}.image`;
}

/**
 * 이 내용이 쓰는 이미지의 ID들(표지 배경, 사진 칸, 구성원 사진). 서버의 SlideContent.imageSlots()와 같은 칸을 본다.
 */
export function usedImageIds(content) {
	return [content.image, ...(content.members ?? []).map((member) => member?.image)]
		.map((slot) => slot?.imageId)
		.filter((imageId) => imageId !== undefined && imageId !== null);
}

/**
 * 이미지 칸 하나를 바꾼 새 내용. slot이 null이면 그 칸에서 사진을 뺀다.
 *
 * @param field 'image' 또는 'members.{순서}.image'
 * @param slot { imageId, fit?, crop? }
 */
export function setImage(content, field, slot) {
	const [key, index] = field.split('.');
	if (key === 'members') {
		const members = [...(content.members ?? [])];
		members[Number(index)] = withImage(members[Number(index)] ?? {}, slot);
		return { ...content, members };
	}
	return withImage(content, slot);
}

function withImage(object, slot) {
	if (slot === null) {
		const { image: removed, ...rest } = object;
		return rest;
	}
	return { ...object, image: slot };
}
