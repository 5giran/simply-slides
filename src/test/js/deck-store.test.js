import assert from 'node:assert/strict';
import { test } from 'node:test';

import { findDeck, forgetDeck, forgetShareToken, listDecks, rememberDeck, rememberShareToken, replaceEditToken } from '../../main/resources/static/js/deck-store.js';

// localStorage 흉내. 문자열만 저장한다.
function fakeStorage(initial = {}) {
	const data = new Map(Object.entries(initial));
	return {
		getItem: (key) => (data.has(key) ? data.get(key) : null),
		setItem: (key, value) => data.set(key, String(value)),
	};
}

test('처음에는 목록이 비어 있다', () => {
	assert.deepEqual(listDecks(fakeStorage()), []);
});

test('덱을 기억하면 최근에 연 것이 맨 위에 온다', () => {
	const storage = fakeStorage();

	rememberDeck({ editToken: 'a', shareToken: 'sa', title: '첫째' }, storage);
	rememberDeck({ editToken: 'b', shareToken: 'sb', title: '둘째' }, storage);

	assert.deepEqual(listDecks(storage).map((deck) => deck.title), ['둘째', '첫째']);
});

test('같은 편집 토큰을 다시 기억하면 줄이 늘지 않고 제목만 바뀐다', () => {
	const storage = fakeStorage();
	rememberDeck({ editToken: 'a', shareToken: 'sa', title: '옛 제목' }, storage);

	rememberDeck({ editToken: 'a', title: '새 제목' }, storage);

	assert.equal(listDecks(storage).length, 1);
	assert.equal(findDeck('a', storage).title, '새 제목');
});

test('다른 기기에서 받은 편집 링크로 열면 공유 토큰 없이 기억하고, 이미 아는 공유 토큰은 지우지 않는다', () => {
	const storage = fakeStorage();
	rememberDeck({ editToken: 'created-here', shareToken: 'share', title: '여기서 만든 덱' }, storage);
	rememberDeck({ editToken: 'from-link', title: '링크로 연 덱' }, storage);

	rememberDeck({ editToken: 'created-here', title: '여기서 만든 덱' }, storage);

	assert.equal(findDeck('created-here', storage).shareToken, 'share');
	assert.equal(findDeck('from-link', storage).shareToken, undefined);
});

test('편집 링크를 새로 만들면 목록의 토큰이 바뀌고 예전 토큰은 남지 않는다', () => {
	const storage = fakeStorage();
	rememberDeck({ editToken: 'old', shareToken: 's', title: '덱' }, storage);

	replaceEditToken('old', 'new', storage);

	assert.equal(findDeck('old', storage), undefined);
	assert.deepEqual(findDeck('new', storage), { editToken: 'new', shareToken: 's', title: '덱' });
});

test('공유 링크를 새로 만들면 새 공유 토큰을 기억하고, 목록의 순서와 편집 토큰은 그대로다', () => {
	const storage = fakeStorage();
	rememberDeck({ editToken: 'a', title: '편집 링크로 연 덱' }, storage);
	rememberDeck({ editToken: 'b', shareToken: 'sb', title: '여기서 만든 덱' }, storage);

	rememberShareToken('a', 'new-sa', storage);
	rememberShareToken('b', 'new-sb', storage);

	assert.deepEqual(listDecks(storage), [
		{ editToken: 'b', title: '여기서 만든 덱', shareToken: 'new-sb' },
		{ editToken: 'a', title: '편집 링크로 연 덱', shareToken: 'new-sa' },
	]);
});

test('끊긴 공유 링크는 잊는다. 덱은 목록에 남는다', () => {
	const storage = fakeStorage();
	rememberDeck({ editToken: 'a', shareToken: 'sa', title: '첫째' }, storage);
	rememberDeck({ editToken: 'b', shareToken: 'sb', title: '둘째' }, storage);

	forgetShareToken('a', storage);

	assert.deepEqual(listDecks(storage), [
		{ editToken: 'b', title: '둘째', shareToken: 'sb' },
		{ editToken: 'a', title: '첫째' },
	]);
	// 잊은 뒤에 덱을 다시 열어 기억해도 끊긴 공유 토큰이 되살아나지 않는다
	rememberDeck({ editToken: 'a', title: '첫째' }, storage);
	assert.equal(findDeck('a', storage).shareToken, undefined);
});

test('목록에 없는 덱의 공유 토큰은 기억하지도 잊지도 않는다', () => {
	const storage = fakeStorage();
	rememberDeck({ editToken: 'a', shareToken: 'sa', title: '첫째' }, storage);

	rememberShareToken('x', 'sx', storage);
	forgetShareToken('x', storage);

	assert.deepEqual(listDecks(storage), [{ editToken: 'a', title: '첫째', shareToken: 'sa' }]);
});

test('목록에서 지운다', () => {
	const storage = fakeStorage();
	rememberDeck({ editToken: 'a', title: '덱' }, storage);

	forgetDeck('a', storage);

	assert.deepEqual(listDecks(storage), []);
});

test('저장된 값이 깨져 있으면 빈 목록으로 본다', () => {
	assert.deepEqual(listDecks(fakeStorage({ 'simply-slides.decks': '{깨진 JSON' })), []);
	assert.deepEqual(listDecks(fakeStorage({ 'simply-slides.decks': '"배열이 아님"' })), []);
});

test('저장소를 쓸 수 없어도(사생활 보호 모드 등) 죽지 않는다', () => {
	const broken = {
		getItem() {
			throw new Error('denied');
		},
		setItem() {
			throw new Error('denied');
		},
	};

	assert.deepEqual(listDecks(broken), []);
	assert.doesNotThrow(() => rememberDeck({ editToken: 'a', title: '덱' }, broken));
});
