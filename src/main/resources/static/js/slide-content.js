// 슬라이드 내용(content)을 다루는 순수 함수들. 원래 내용은 바꾸지 않고 새 내용을 돌려준다.
// 여기의 개수 검사는 안내용이다. 규칙의 최종 판단은 서버(LayoutRules)가 한다.

// 서버의 LayoutRules.MAX_TEAM_MEMBERS와 같은 값. 화면은 7명째를 보내기 전에 "다음 장에 이어 만들까요?"를 묻는다.
export const MAX_TEAM_MEMBERS = 6;

/**
 * 레이아웃 고르기에 나오는 것(docs/spec.md "화면"): 강조 레이아웃 4개 + 구성원·목차. 표지는 덱마다 고정이라 없다.
 * - first: 만들 때 먼저 받는 필수 칸의 이름
 * - needsImage: 사진이 필수인 레이아웃. 이미지 기능이 붙기 전까지는 고를 수 없다
 * - sample: 고르기 화면의 미리보기에 그릴 내용
 */
export const LAYOUT_CHOICES = [
	{ layout: 'STATEMENT', group: 'emphasis', name: '한 문장', first: '강조할 문장', sample: { text: '한 장에 하나만' } },
	{ layout: 'FULL_PHOTO', group: 'emphasis', name: '사진 꽉', needsImage: true, sample: {} },
	{ layout: 'PHOTO_TEXT', group: 'emphasis', name: '사진+글', needsImage: true, sample: { text: '글' } },
	{ layout: 'BIG_NUMBER', group: 'emphasis', name: '큰 숫자', first: '강조할 숫자', sample: { number: '87%', description: '설명 한 줄' } },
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

/** 새 슬라이드의 내용: 레이아웃의 필수 칸 하나를 채운 모양. */
export function newContent(layout, text) {
	switch (layout) {
		case 'STATEMENT': return { text };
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

	return withField(content, key, value, REQUIRED_FIELDS.has(key));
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
