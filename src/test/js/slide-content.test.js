import assert from 'node:assert/strict';
import { test } from 'node:test';

import {
	LAYOUT_CHOICES, MAX_TEAM_MEMBERS, addAgendaItem, addTeamMember, changeLayout, defaultImageField, droppedMessage, getField, imageRequired, imageSlotKind,
	layoutChangeTargets, newContent, setField, setImage,
} from '../../main/resources/static/js/slide-content.js';
import { deepFreeze } from './support.js';

test('레이아웃 고르기: 강조 레이아웃 4개와 구성원·목차를 고를 수 있고 표지는 없다', () => {
	const ids = (group) => LAYOUT_CHOICES.filter((choice) => choice.group === group).map((choice) => choice.layout);

	assert.deepEqual(ids('emphasis'), ['STATEMENT', 'FULL_PHOTO', 'PHOTO_TEXT', 'BIG_NUMBER']);
	assert.deepEqual(ids('structure'), ['TEAM', 'AGENDA']);
});

test('사진이 필수인 레이아웃은 사진을 먼저 골라야 만들 수 있다고 표시한다', () => {
	const needsImage = LAYOUT_CHOICES.filter((choice) => choice.needsImage).map((choice) => choice.layout);

	assert.deepEqual(needsImage, ['FULL_PHOTO', 'PHOTO_TEXT']);
});

test('새 슬라이드의 내용은 레이아웃의 필수 칸 하나를 채운 모양이다', () => {
	assert.deepEqual(newContent('STATEMENT', '문장'), { text: '문장' });
	assert.deepEqual(newContent('BIG_NUMBER', '87%'), { number: '87%' });
	assert.deepEqual(newContent('TEAM', '오기란'), { members: [{ name: '오기란' }] });
	assert.deepEqual(newContent('AGENDA', '배경'), { items: ['배경'] });
});

test('사진이 필수인 레이아웃의 새 내용에는 고른 사진이 들어간다', () => {
	assert.deepEqual(newContent('FULL_PHOTO', null, { imageId: 7 }), { image: { imageId: 7 } });
	assert.deepEqual(newContent('PHOTO_TEXT', '글', { imageId: 7 }), { image: { imageId: 7 }, text: '글' });
});

test('칸의 값을 읽는다', () => {
	const content = { members: [{ name: '가' }, { name: '나', role: '개발' }], items: ['a', 'b'] };

	assert.equal(getField(content, 'members.1.role'), '개발');
	assert.equal(getField(content, 'items.0'), 'a');
	assert.equal(getField(content, 'members.0.role'), undefined);
	assert.equal(getField({}, 'members.3.name'), undefined);
});

test('칸의 값을 바꾼 새 내용을 돌려주고 원래 내용은 그대로 둔다', () => {
	const content = deepFreeze({ title: '옛 제목', subtitle: '부제' });

	const changed = setField(content, 'title', '새 제목');

	assert.deepEqual(changed, { title: '새 제목', subtitle: '부제' });
	assert.equal(content.title, '옛 제목');
});

test('구성원과 목차는 몇 번째 칸인지로 바꾼다', () => {
	const team = deepFreeze({ members: [{ name: '가' }, { name: '나' }] });
	const agenda = deepFreeze({ items: ['a', 'b'] });

	assert.deepEqual(setField(team, 'members.1.role', '개발'), { members: [{ name: '가' }, { name: '나', role: '개발' }] });
	assert.deepEqual(setField(agenda, 'items.0', 'A'), { items: ['A', 'b'] });
});

test('선택 칸을 비우면 그 칸을 내용에서 뺀다(빈 문자열을 저장하지 않는다)', () => {
	assert.deepEqual(setField({ title: '제목', subtitle: '부제' }, 'subtitle', '  '), { title: '제목' });
	assert.deepEqual(setField({ members: [{ name: '가', role: '기획' }] }, 'members.0.role', ''), { members: [{ name: '가' }] });
});

test('구성원의 이름을 비우면 그 사람을, 목차 항목을 비우면 그 항목을 뺀다', () => {
	const team = { members: [{ name: '가' }, { name: '나' }, { name: '다' }] };

	assert.deepEqual(setField(team, 'members.1.name', ''), { members: [{ name: '가' }, { name: '다' }] });
	assert.deepEqual(setField({ items: ['a', 'b'] }, 'items.0', ' '), { items: ['b'] });
});

test('마지막 한 명, 마지막 한 항목은 빼지 않고 빈 값으로 보낸다(거부는 서버가 한다)', () => {
	assert.deepEqual(setField({ members: [{ name: '가' }] }, 'members.0.name', ''), { members: [{ name: '' }] });
	assert.deepEqual(setField({ items: ['a'] }, 'items.0', ''), { items: [''] });
});

test('필수 글자 칸은 비워도 빈 값 그대로 보낸다(거부는 서버가 한다)', () => {
	assert.deepEqual(setField({ text: '문장' }, 'text', ''), { text: '' });
});

test('구성원을 더한다', () => {
	const team = deepFreeze({ members: [{ name: '가' }] });

	assert.deepEqual(addTeamMember(team, '나'), { members: [{ name: '가' }, { name: '나' }] });
});

test('구성원이 6명이면 더하지 않고 null을 돌려준다(화면이 다음 장을 묻는다)', () => {
	const full = { members: Array.from({ length: MAX_TEAM_MEMBERS }, (_, i) => ({ name: `구성원 ${i + 1}` })) };

	assert.equal(MAX_TEAM_MEMBERS, 6);
	assert.equal(addTeamMember(full, '일곱째'), null);
	assert.notEqual(addTeamMember({ members: full.members.slice(0, 5) }, '여섯째'), null);
});

test('목차 항목을 더한다', () => {
	assert.deepEqual(addAgendaItem(deepFreeze({ items: ['a'] }), 'b'), { items: ['a', 'b'] });
});

// ── 이미지 칸 ──

test('이미지 칸이 있는 레이아웃과 그 칸의 종류, 필수 여부', () => {
	assert.equal(imageSlotKind('FRONT_COVER'), 'cover');
	assert.equal(imageSlotKind('BACK_COVER'), 'cover');
	assert.equal(imageSlotKind('TEAM'), 'member');
	assert.equal(imageSlotKind('FULL_PHOTO'), 'full-photo');
	assert.equal(imageSlotKind('PHOTO_TEXT'), 'photo-text');
	for (const layout of ['STATEMENT', 'BIG_NUMBER', 'AGENDA']) {
		assert.equal(imageSlotKind(layout), null, layout);
	}
	assert.deepEqual(['FRONT_COVER', 'BACK_COVER', 'TEAM', 'FULL_PHOTO', 'PHOTO_TEXT'].filter(imageRequired), ['FULL_PHOTO', 'PHOTO_TEXT']);
});

test('[이미지] 버튼이 사진을 넣을 칸: 구성원 페이지는 아직 사진이 없는 첫 사람', () => {
	assert.equal(defaultImageField('FULL_PHOTO', {}), 'image');
	assert.equal(defaultImageField('FRONT_COVER', { title: '제목' }), 'image');
	assert.equal(defaultImageField('STATEMENT', { text: '문장' }), null);
	assert.equal(defaultImageField('TEAM', { members: [{ name: '가', image: { imageId: 1 } }, { name: '나' }] }), 'members.1.image');
	assert.equal(defaultImageField('TEAM', { members: [{ name: '가', image: { imageId: 1 } }] }), 'members.0.image');
});

test('이미지 칸에 사진을 넣거나 바꾼 새 내용을 돌려주고 원래 내용은 그대로 둔다', () => {
	const cover = deepFreeze({ title: '제목' });
	const team = deepFreeze({ members: [{ name: '가', role: '기획' }, { name: '나' }] });

	assert.deepEqual(setImage(cover, 'image', { imageId: 3 }), { title: '제목', image: { imageId: 3 } });
	assert.deepEqual(setImage(team, 'members.1.image', { imageId: 4 }), { members: [{ name: '가', role: '기획' }, { name: '나', image: { imageId: 4 } }] });
	assert.equal(getField(setImage(team, 'members.0.image', { imageId: 5 }), 'members.0.image').imageId, 5);
});

test('사진을 빼면 그 칸을 내용에서 뺀다', () => {
	const cover = deepFreeze({ title: '제목', image: { imageId: 3, fit: 'CONTAIN' } });
	const team = deepFreeze({ members: [{ name: '가', image: { imageId: 4 } }] });

	assert.deepEqual(setImage(cover, 'image', null), { title: '제목' });
	assert.deepEqual(setImage(team, 'members.0.image', null), { members: [{ name: '가' }] });
});

test('구성원의 이름이나 역할을 고쳐도 사진은 그대로다', () => {
	const team = deepFreeze({ members: [{ name: '가', image: { imageId: 4 } }] });

	assert.deepEqual(setField(team, 'members.0.name', '나'), { members: [{ name: '나', image: { imageId: 4 } }] });
	assert.deepEqual(setField(team, 'members.0.role', '기획'), { members: [{ name: '가', image: { imageId: 4 }, role: '기획' }] });
});

// ── 레이아웃 바꾸기 (docs/acceptance.md "레이아웃 바꾸기 (화면)") ──

const CROP = { x: 0, y: 0.1, width: 1, height: 0.75 };
// 칸이 모두 찬 내용. 사진에는 표시 방식과 보일 영역이 모두 있다.
const FULL = deepFreeze({
	STATEMENT: { text: '문장' },
	FULL_PHOTO: { image: { imageId: 7, fit: 'CONTAIN', crop: CROP }, caption: '캡션' },
	PHOTO_TEXT: { image: { imageId: 7, fit: 'CONTAIN', crop: CROP }, text: '글' },
	BIG_NUMBER: { number: '87%', description: '설명' },
});
const MOVED_IMAGE = { imageId: 7, fit: 'CONTAIN' };

// [원래, 바뀔 레이아웃, 바뀐 내용, 버려지는 칸, 모자란 것]
const CHANGES = [
	['STATEMENT', 'FULL_PHOTO', { caption: '문장' }, [], { text: null, image: true }],
	['STATEMENT', 'PHOTO_TEXT', { text: '문장' }, [], { text: null, image: true }],
	['STATEMENT', 'BIG_NUMBER', { number: '문장' }, [], { text: null, image: false }],
	['FULL_PHOTO', 'STATEMENT', { text: '캡션' }, ['사진'], { text: null, image: false }],
	['FULL_PHOTO', 'PHOTO_TEXT', { image: MOVED_IMAGE, text: '캡션' }, [], { text: null, image: false }],
	['FULL_PHOTO', 'BIG_NUMBER', { number: '캡션' }, ['사진'], { text: null, image: false }],
	['PHOTO_TEXT', 'STATEMENT', { text: '글' }, ['사진'], { text: null, image: false }],
	['PHOTO_TEXT', 'FULL_PHOTO', { image: MOVED_IMAGE, caption: '글' }, [], { text: null, image: false }],
	['PHOTO_TEXT', 'BIG_NUMBER', { number: '글' }, ['사진'], { text: null, image: false }],
	['BIG_NUMBER', 'STATEMENT', { text: '87%' }, ['설명'], { text: null, image: false }],
	['BIG_NUMBER', 'FULL_PHOTO', { caption: '87%' }, ['설명'], { text: null, image: true }],
	['BIG_NUMBER', 'PHOTO_TEXT', { text: '87%' }, ['설명'], { text: null, image: true }],
];

test('레이아웃 바꾸기: 강조 레이아웃끼리는 서로 바꿀 수 있고 자기 자신은 없다', () => {
	const targets = (layout) => layoutChangeTargets(layout).map((choice) => choice.layout);

	assert.deepEqual(targets('STATEMENT'), ['FULL_PHOTO', 'PHOTO_TEXT', 'BIG_NUMBER']);
	assert.deepEqual(targets('FULL_PHOTO'), ['STATEMENT', 'PHOTO_TEXT', 'BIG_NUMBER']);
	assert.deepEqual(targets('PHOTO_TEXT'), ['STATEMENT', 'FULL_PHOTO', 'BIG_NUMBER']);
	assert.deepEqual(targets('BIG_NUMBER'), ['STATEMENT', 'FULL_PHOTO', 'PHOTO_TEXT']);
});

test('레이아웃 바꾸기: 구성원·목차·앞표지·뒷표지는 바꿀 수 있는 레이아웃이 없다', () => {
	for (const layout of ['TEAM', 'AGENDA', 'FRONT_COVER', 'BACK_COVER']) {
		assert.deepEqual(layoutChangeTargets(layout), [], layout);
	}
	assert.throws(() => changeLayout('TEAM', { members: [{ name: '가' }] }, 'STATEMENT'));
	assert.throws(() => changeLayout('STATEMENT', { text: '문장' }, 'AGENDA'));
});

test('레이아웃 바꾸기: 12가지 조합에서 글은 글 칸으로 순서대로, 사진은 사진 칸으로 옮기고 받을 칸이 없는 내용은 버려지는 것으로 나온다', () => {
	assert.equal(CHANGES.length, 12);
	for (const [from, to, content, dropped, missing] of CHANGES) {
		assert.deepEqual(changeLayout(from, FULL[from], to), { content, dropped, missing }, `${from} → ${to}`);
	}
});

test('레이아웃 바꾸기: 버려지는 칸이 비어 있으면 버려지는 것이 없다', () => {
	assert.deepEqual(changeLayout('BIG_NUMBER', { number: '87%' }, 'STATEMENT').dropped, []);
	assert.deepEqual(changeLayout('BIG_NUMBER', { number: '87%', description: '  ' }, 'STATEMENT').dropped, []);
});

test('레이아웃 바꾸기: 옮긴 사진은 표시 방식은 그대로이고 보일 영역은 없다', () => {
	const filled = changeLayout('FULL_PHOTO', { image: { imageId: 7, crop: CROP } }, 'PHOTO_TEXT');
	const contained = changeLayout('PHOTO_TEXT', FULL.PHOTO_TEXT, 'FULL_PHOTO');

	assert.deepEqual(filled.content.image, { imageId: 7 });
	assert.deepEqual(contained.content.image, { imageId: 7, fit: 'CONTAIN' });
});

test('레이아웃 바꾸기: 바뀔 레이아웃의 필수 글이 비어 있으면 그 칸의 이름이 나오고, 선택 글은 비어도 된다', () => {
	const photoOnly = deepFreeze({ image: { imageId: 7 } });

	assert.deepEqual(changeLayout('FULL_PHOTO', photoOnly, 'STATEMENT'), { content: {}, dropped: ['사진'], missing: { text: 'text', image: false } });
	assert.deepEqual(changeLayout('FULL_PHOTO', photoOnly, 'PHOTO_TEXT'), { content: { image: { imageId: 7 } }, dropped: [], missing: { text: 'text', image: false } });
	assert.deepEqual(changeLayout('FULL_PHOTO', photoOnly, 'BIG_NUMBER').missing, { text: 'number', image: false });
	// 사진 꽉의 캡션은 선택 칸이다
	assert.deepEqual(changeLayout('PHOTO_TEXT', { image: { imageId: 7 }, text: ' ' }, 'FULL_PHOTO'), { content: { image: { imageId: 7 } }, dropped: [], missing: { text: null, image: false } });
});

test('레이아웃 바꾸기: 모자란 칸을 채우면 서버에 보낼 내용이 된다', () => {
	const change = changeLayout('BIG_NUMBER', { number: '87%' }, 'PHOTO_TEXT');

	assert.deepEqual(setImage(change.content, 'image', { imageId: 3 }), { text: '87%', image: { imageId: 3 } });
	assert.deepEqual(setField(changeLayout('FULL_PHOTO', { image: { imageId: 7 } }, 'STATEMENT').content, 'text', '새 문장'), { text: '새 문장' });
});

// ── 강조가 따라간다 (docs/acceptance.md 2절 "강조 고르기") ──

const EMPHASIZED = deepFreeze({ text: '메모에서 발표까지 10분', emphasis: { field: 'text', start: 5, end: 9 } });

test('글을 고치면 강조가 따라가고, 강조한 글자가 모두 사라지면 값을 뺀다', () => {
	assert.deepEqual(setField(EMPHASIZED, 'text', '내 메모에서 발표까지 10분').emphasis, { field: 'text', start: 7, end: 11 });
	assert.deepEqual(setField(EMPHASIZED, 'text', '메모에서 10분'), { text: '메모에서 10분' });
	assert.deepEqual(setField(EMPHASIZED, 'text', ''), { text: '' });
});

test('다른 칸을 고치면 강조는 그대로다', () => {
	const content = deepFreeze({ title: '제목', ...EMPHASIZED });

	assert.deepEqual(setField(content, 'title', '새 제목'), { ...content, title: '새 제목' });
});

test('레이아웃 바꾸기: 강조는 글과 함께 옮겨지고, 강조를 고를 수 없는 레이아웃에서는 사라진다', () => {
	const photo = deepFreeze({ image: { imageId: 7 }, ...EMPHASIZED });

	assert.deepEqual(changeLayout('STATEMENT', EMPHASIZED, 'PHOTO_TEXT').content, EMPHASIZED);
	assert.deepEqual(changeLayout('PHOTO_TEXT', photo, 'STATEMENT').content, EMPHASIZED);
	assert.deepEqual(changeLayout('STATEMENT', EMPHASIZED, 'BIG_NUMBER').content, { number: EMPHASIZED.text });
	assert.deepEqual(changeLayout('PHOTO_TEXT', photo, 'FULL_PHOTO').content, { image: { imageId: 7 }, caption: EMPHASIZED.text });
	// 강조가 버려지는 것은 확인 창에 알리지 않는다(글은 남는다)
	assert.deepEqual(changeLayout('STATEMENT', EMPHASIZED, 'BIG_NUMBER').dropped, []);
});

test('레이아웃 바꾸기: 확인 문장은 빠지는 칸을 적고, 글은 되돌릴 수 없다는 것과 사진은 덱에 남는다는 것을 구분한다', () => {
	assert.equal(droppedMessage(['설명']), '새 레이아웃에 자리가 없어서 빠지는 칸: 설명. 빠진 글은 되돌릴 수 없어요.');
	assert.equal(droppedMessage(['사진']), '새 레이아웃에 자리가 없어서 빠지는 칸: 사진. 사진은 "이 덱에서 쓴 이미지"에 남아요.');
});

test('새 장의 첫 글과 레이아웃을 바꿀 때 받는 글은 한 문장과 사진+글에서만 여러 줄이다', () => {
	assert.deepEqual(LAYOUT_CHOICES.filter((choice) => choice.multiline).map((choice) => choice.layout), ['STATEMENT', 'PHOTO_TEXT']);
});
