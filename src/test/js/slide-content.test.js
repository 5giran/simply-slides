import assert from 'node:assert/strict';
import { test } from 'node:test';

import {
	LAYOUT_CHOICES, MAX_TEAM_MEMBERS, addAgendaItem, addTeamMember, defaultImageField, getField, imageRequired, imageSlotKind,
	newContent, setField, setImage,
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
