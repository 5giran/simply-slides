import assert from 'node:assert/strict';
import { test } from 'node:test';

import { ApiError } from '../../main/resources/static/js/api.js';
import { toDom } from '../../main/resources/static/js/dom.js';
import {
	MAX_QUERY_LENGTH, importErrorMessage, importFailureMessage, isLastPage, moreStarted, newStockState, normalizeQuery, previewImage, sameQuery,
	searchFailed, searchFinished, searchMessage, searchStarted, stockPreviewView, stockResultsView, stockSearchView, useFallback,
} from '../../main/resources/static/js/stock-photos.js';
import { byClass, deepFreeze, elements, fakeDocument, texts } from './support.js';

// 검색 응답의 사진 하나(docs/api.md "무료 소재"). 작은 주소는 cdn.pixabay.com, 큰 주소는 pixabay.com/get/ 이다.
function photo(id, extra = {}) {
	return {
		id,
		thumbnailUrl: `https://cdn.pixabay.com/photo/2013/05/26/12/14/flower-${id}_150.jpg`,
		previewUrl: `https://pixabay.com/get/g7cd6${id}_640.jpg`,
		width: 640,
		height: 355,
		authorName: 'blizniak',
		authorUrl: 'https://pixabay.com/users/817/',
		sourceUrl: `https://pixabay.com/photos/flower-${id}/`,
		...extra,
	};
}

const photos = (count, from = 1) => Array.from({ length: count }, (_, i) => photo(from + i));
const found = (count, from = 1) => ({ available: true, photos: photos(count, from) });
const noop = () => {};
const actions = { preview: noop, more: noop, insert: noop };
const links = (tree) => elements(tree).filter((node) => node.tag === 'a');
const imgs = (tree) => elements(tree).filter((node) => node.tag === 'img');
const buttons = (tree) => elements(tree).filter((node) => node.tag === 'button');
const label = (node) => texts(node).join('');
const noCode = (message) => assert.doesNotMatch(message, /[A-Z]{2,}_|\(\d{3}\)/, '에러 코드나 상태 번호를 그대로 보여 주지 않는다');

// 검색 하나를 처음부터 끝까지: 보냄 → 응답.
function searched(query, result, stock = newStockState()) {
	return searchFinished(searchStarted(stock, query), 1, result);
}

// ── 검색어 ──

test('검색어는 앞뒤 공백을 빼고 이어진 공백을 하나로 줄여 보낸다', () => {
	assert.equal(normalizeQuery('  노란   꽃 '), '노란 꽃');
	assert.equal(normalizeQuery('   '), '');
	assert.equal(normalizeQuery(undefined), '');
});

test('공백과 대소문자만 다른 검색어는 같은 검색이다(다시 보내지 않는다)', () => {
	assert.equal(sameQuery('  Yellow   FLOWER ', 'yellow flower'), true);
	assert.equal(sameQuery('yellow flower', 'yellow flowers'), false);
});

// ── 마지막 쪽 ──

test('20장보다 적게 오면 마지막 쪽이다', () => {
	assert.equal(isLastPage(20, 1), false);
	assert.equal(isLastPage(19, 1), true);
	assert.equal(isLastPage(0, 3), true);
});

test('25쪽은 20장이 와도 마지막 쪽이다(서버가 26쪽을 받지 않는다)', () => {
	assert.equal(isLastPage(20, 24), false);
	assert.equal(isLastPage(20, 25), true);
});

// ── 검색 상태 ──

test('검색을 보내면 앞 검색의 결과를 비우고 기다리는 상태가 된다', () => {
	const before = deepFreeze(searched('cat', found(20)));

	const stock = searchStarted(before, '노란 꽃');

	assert.deepEqual([stock.query, stock.loading, stock.photos.length, stock.page, stock.end, stock.scrollTop], ['노란 꽃', true, 0, 0, false, 0]);
});

test('다음 쪽은 받은 사진 뒤에 이어 붙이고, 20장이 다 왔으면 더 볼 수 있다', () => {
	const first = deepFreeze(searched('cat', found(20)));

	const second = searchFinished(moreStarted(first), 2, found(20, 21));

	assert.equal(moreStarted(first).photos.length, 20, '받는 동안에도 앞 쪽은 그대로 보인다');
	assert.deepEqual([second.photos.length, second.page, second.end, second.loading], [40, 2, false, false]);
	assert.deepEqual(second.photos.map((item) => item.id), Array.from({ length: 40 }, (_, i) => i + 1));
});

test('20장보다 적게 온 쪽에서 끝난다', () => {
	const stock = searchFinished(moreStarted(searched('cat', found(20))), 2, found(7, 21));

	assert.deepEqual([stock.photos.length, stock.end], [27, true]);
});

test('쪽 사이에 같은 사진이 또 오면 한 번만 둔다', () => {
	const stock = searchFinished(moreStarted(searched('cat', found(20))), 2, found(20, 20));

	assert.equal(stock.photos.length, 39);
	assert.equal(new Set(stock.photos.map((item) => item.id)).size, 39);
	assert.equal(stock.end, false, '끝인지는 받은 장수로 본다(겹친 것을 빼기 전)');
});

test('검색할 수 없다는 응답(200, available: false)은 결과 없음과 다른 상태다', () => {
	const unavailable = searched('cat', { available: false, photos: [] });
	const empty = searched('cat', { available: true, photos: [] });

	assert.equal(unavailable.problem.kind, 'unavailable');
	assert.equal(empty.problem, null);
	assert.deepEqual([empty.page, empty.end], [1, true]);
});

test('다음 쪽이 안 돼도 받아 둔 사진은 그대로 남는다', () => {
	const first = searched('cat', found(20));

	const unavailable = searchFinished(moreStarted(first), 2, { available: false, photos: [] });
	const failed = searchFailed(moreStarted(first), new ApiError(0));

	for (const stock of [unavailable, failed]) {
		assert.deepEqual([stock.photos.length, stock.page, stock.end, stock.loading], [20, 1, false, false]);
	}
});

test('가져온 사진의 기록(사진 ID → 덱 이미지 ID)은 검색을 새로 해도 남는다', () => {
	const stock = newStockState();
	stock.imported.set(113735, 12);

	assert.equal(searched('cat', found(3), stock).imported.get(113735), 12);
});

// ── 상태별 문장 ──

test('검색하기 전에는 문장이 없다', () => {
	assert.equal(searchMessage(newStockState()), null);
});

test('검색 상태마다 다른 문장을 고른다', () => {
	const messages = {
		loading: searchMessage(searchStarted(newStockState(), 'cat')),
		unavailable: searchMessage(searched('cat', { available: false, photos: [] })),
		empty: searchMessage(searched('cat', { available: true, photos: [] })),
		rateLimited: searchMessage(searchFailed(searchStarted(newStockState(), 'cat'), new ApiError(429, { code: 'RATE_LIMITED' }, 12))),
		offline: searchMessage(searchFailed(searchStarted(newStockState(), 'cat'), new ApiError(0))),
		failed: searchMessage(searchFailed(searchStarted(newStockState(), 'cat'), new ApiError(500))),
		end: searchMessage(searched('cat', found(7))),
	};

	assert.equal(new Set(Object.values(messages)).size, Object.keys(messages).length, '문장이 서로 다르다');
	Object.values(messages).forEach(noCode);
	assert.match(messages.unavailable, /지금은 .*검색할 수 없어요.*올려/);
	assert.match(messages.empty, /"cat"에 맞는 사진이 없어요.*검색어를 바꿔/);
	assert.match(messages.rateLimited, /12초 뒤에 다시 검색/);
});

test('사진이 있고 더 볼 것도 있으면 문장이 없다', () => {
	assert.equal(searchMessage(searched('cat', found(20))), null);
	assert.equal(searchMessage(moreStarted(searched('cat', found(20)))), null);
});

test('몇 초 뒤인지 모르는 429에는 "잠시"라고 한다', () => {
	const message = searchMessage(searchFailed(searchStarted(newStockState(), 'cat'), new ApiError(429, { code: 'RATE_LIMITED' })));

	assert.match(message, /잠시 뒤에 다시 검색/);
});

test('검색어는 문장에 글자 그대로 들어간다', () => {
	const tree = stockResultsView(searched('<b>cat</b>', { available: true, photos: [] }), actions);

	assert.ok(texts(tree).some((text) => text.includes('<b>cat</b>')));
	assert.equal(elements(tree).some((node) => node.tag === 'b'), false);
});

// ── 가져오기 실패 문장 ──

test('가져오기의 실패마다 다음에 할 일을 알 수 있는 다른 문장을 보여 준다', () => {
	const messages = {
		gone: importErrorMessage(new ApiError(404, { code: 'NOT_FOUND' })),
		unavailable: importErrorMessage(new ApiError(503, { code: 'STOCK_UNAVAILABLE' }, 10)),
		queueFull: importErrorMessage(new ApiError(503, { code: 'QUEUE_FULL' }, 5)),
		rateLimited: importErrorMessage(new ApiError(429, { code: 'RATE_LIMITED' }, 40)),
		deckFull: importErrorMessage(new ApiError(400, { code: 'DECK_LIMIT_EXCEEDED' })),
		offline: importErrorMessage(new ApiError(0)),
	};

	assert.equal(new Set(Object.values(messages)).size, Object.keys(messages).length, '문장이 서로 다르다');
	Object.values(messages).forEach(noCode);
	assert.match(messages.gone, /내려갔어요.*다른 사진/);
	assert.match(messages.unavailable, /10초 뒤에 다시/);
	assert.match(messages.queueFull, /잠시 뒤에 다시 눌러/);
	assert.match(messages.rateLimited, /40초 뒤에 다시/);
	assert.match(messages.deckFull, /300장/);
});

test('내려받기 실패는 다시 누르라고 하고, 그 밖의 처리 실패는 올린 사진과 같은 문장을 쓴다', () => {
	assert.match(importFailureMessage('DOWNLOAD_FAILED'), /내려받지 못했어요.*다시 눌러/);
	assert.match(importFailureMessage('DECODE_FAILED'), /파일이 깨져서/);
	for (const reason of ['DOWNLOAD_FAILED', 'DECODE_FAILED', undefined]) {
		noCode(importFailureMessage(reason));
	}
});

// ── 검색어 입력 줄 ──

test('검색은 [검색]을 눌렀을 때만 보낸다: 버튼은 폼의 제출 버튼이고 입력 칸은 글자를 칠 때 아무것도 보내지 않는다', () => {
	const tree = stockSearchView('노란 꽃');

	const input = elements(tree).find((node) => node.tag === 'input');
	const submit = buttons(tree)[0];
	assert.deepEqual([submit.attrs.type, submit.attrs.value, label(submit)], ['submit', 'stock-search', '검색']);
	assert.deepEqual([input.attrs.type, input.attrs.value, input.attrs.maxlength, input.attrs.enterkeyhint], ['search', '노란 꽃', String(MAX_QUERY_LENGTH), 'search']);
	assert.equal(Object.keys(input.attrs).some((name) => name.startsWith('on')), false);
});

// ── 결과 ──

test('검색 결과 위에 "Pixabay 제공" 링크가 있다(결과가 없을 때도)', () => {
	for (const stock of [newStockState(), searched('cat', found(20)), searched('cat', { available: false, photos: [] })]) {
		const provider = links(stockResultsView(stock, actions)).find((node) => label(node) === 'Pixabay 제공');

		assert.equal(provider.attrs.href, 'https://pixabay.com/');
		assert.equal(provider.attrs.target, '_blank');
		assert.equal(provider.attrs.rel, 'noopener noreferrer');
	}
});

test('결과는 사진과 작가 이름이 든 칸이고, 누르면 그 사진을 크게 본다(바로 넣지 않는다)', () => {
	const opened = [];
	const tree = stockResultsView(searched('cat', found(3)), { ...actions, preview: (item) => opened.push(item.id) });

	const tiles = byClass(tree, 'stock-tile');
	tiles[1].attrs.onclick({});

	assert.equal(tiles.length, 3);
	assert.deepEqual(opened, [2]);
	assert.deepEqual(texts(tiles[0]), ['blizniak']);
	assert.equal(tiles[0].attrs['aria-label'], 'blizniak의 사진 크게 보기');
	assert.equal(imgs(tiles[0])[0].attrs.loading, 'lazy');
});

test('더 볼 것이 있을 때만 [더 보기]가 있고, 받는 동안에는 누르기를 받지 않는다고 알린다', () => {
	const more = (stock) => buttons(stockResultsView(stock, actions)).find((node) => node.attrs['data-key'] === 'stock-more');
	const first = searched('cat', found(20));

	assert.equal(label(more(first)), '더 보기');
	assert.equal(more(first).attrs['aria-disabled'], 'false');
	assert.equal(label(more(moreStarted(first))), '불러오는 중…');
	assert.equal(more(moreStarted(first)).attrs['aria-disabled'], 'true');
	assert.equal(more(searched('cat', found(7))), undefined);
	assert.equal(more(newStockState()), undefined);
});

test('검색할 수 없을 때와 결과가 없을 때는 격자 없이 문장만 보인다', () => {
	for (const result of [{ available: false, photos: [] }, { available: true, photos: [] }]) {
		const tree = stockResultsView(searched('cat', result), actions);

		assert.equal(byClass(tree, 'image-grid').length, 0);
		assert.equal(byClass(tree, 'empty').length, 1);
		assert.equal(byClass(tree, 'empty')[0].attrs.role, 'status');
	}
});

// ── 미리보기 주소 ──

test('미리보기는 큰 주소를 쓰고, 받지 못했을 때 바꿀 작은 주소를 적어 둔다', () => {
	const image = previewImage(photo(1), 'stock-preview__img');

	assert.equal(image.attrs.src, photo(1).previewUrl);
	assert.equal(image.attrs['data-fallback'], photo(1).thumbnailUrl);
	assert.equal(image.attrs.onerror, useFallback);
});

test('격자의 사진은 화면에 가까워질 때 받는다 (한 쪽 20장을 한꺼번에 받지 않는다)', () => {
	const image = previewImage(photo(1), 'stock-tile__img', { lazy: true });

	assert.equal(image.attrs.src, photo(1).previewUrl);
	assert.equal(image.attrs['data-fallback'], photo(1).thumbnailUrl);
	assert.equal(image.attrs.loading, 'lazy');
});

test('큰 주소를 받지 못하면 작은 주소로 한 번만 바꾼다', () => {
	const attributes = { 'data-fallback': 'https://cdn.pixabay.com/a_150.jpg' };
	const image = {
		src: 'https://pixabay.com/get/dead_640.jpg',
		getAttribute: (name) => attributes[name] ?? null,
		removeAttribute: (name) => delete attributes[name],
	};

	useFallback({ currentTarget: image });
	assert.equal(image.src, 'https://cdn.pixabay.com/a_150.jpg');

	// 작은 주소마저 실패하면 더 바꾸지 않는다(끝없이 다시 받지 않는다).
	image.src = 'changed-by-browser';
	useFallback({ currentTarget: image });
	assert.equal(image.src, 'changed-by-browser');
});

test('큰 주소가 없으면 작은 주소로 그리고, 둘 다 없으면 그리지 않는다', () => {
	const onlySmall = previewImage(photo(1, { previewUrl: undefined }), 'x');

	assert.equal(onlySmall.attrs.src, photo(1).thumbnailUrl);
	assert.equal(onlySmall.attrs['data-fallback'], null);
	assert.equal(previewImage(photo(1, { previewUrl: null, thumbnailUrl: null }), 'x'), null);
});

test('Pixabay의 두 출처가 아닌 미리보기 주소는 쓰지 않는다', () => {
	const bad = ['https://evil.example/a.jpg', 'http://pixabay.com/get/a.jpg', 'https://pixabay.com.evil.example/a.jpg', 'https://evilpixabay.com/a.jpg',
		'javascript:alert(1)', 'https://pixabay.com/get/a b.jpg', 42];
	for (const address of bad) {
		assert.equal(previewImage(photo(1, { previewUrl: address, thumbnailUrl: address }), 'x'), null, String(address));
	}
	assert.equal(previewImage(photo(1, { previewUrl: 'https://evil.example/a.jpg' }), 'x').attrs.src, photo(1).thumbnailUrl);
});

// ── 크게 보기 ──

const idle = { step: 'idle', message: null, canInsert: true };

test('크게 보기에는 작가와 사진 페이지 링크, [넣기]가 있고 넣으면 출처가 표시된다고 알려 준다', () => {
	let inserted = 0;
	const tree = stockPreviewView(photo(1), idle, { insert: () => inserted++ });

	const insert = buttons(tree).find((node) => node.attrs['data-key'] === 'insert');
	insert.attrs.onclick({});

	assert.equal(inserted, 1);
	assert.equal(label(insert), '넣기');
	assert.equal(insert.attrs.disabled, false);
	assert.deepEqual(links(tree).map((node) => [label(node), node.attrs.href]), [
		['blizniak', 'https://pixabay.com/users/817/'],
		['Pixabay에서 보기', 'https://pixabay.com/photos/flower-1/'],
	]);
	assert.ok(texts(tree).some((text) => text.includes('"Image by blizniak from Pixabay"')));
	// 파일이 오기 전에 자리를 잡는다.
	assert.deepEqual([imgs(tree)[0].attrs.width, imgs(tree)[0].attrs.height], [640, 355]);
});

test('가져오는 동안에는 [넣기]를 누를 수 없다(같은 사진을 연달아 누르지 못한다)', () => {
	const insert = buttons(stockPreviewView(photo(1), { step: 'working', message: null, canInsert: true }, actions))[0];

	assert.equal(insert.attrs.disabled, true);
	assert.equal(label(insert), '가져오는 중…');
});

test('실패하면 이유를 보여 주고 다시 누를 수 있다', () => {
	const tree = stockPreviewView(photo(1), { step: 'failed', message: '이 사진은 Pixabay에서 내려갔어요. 다른 사진을 골라 주세요.', canInsert: true }, actions);

	assert.deepEqual(texts(byClass(tree, 'dialog__text')[0]), ['이 사진은 Pixabay에서 내려갔어요. 다른 사진을 골라 주세요.']);
	assert.equal(byClass(tree, 'dialog__text')[0].attrs.role, 'status');
	assert.equal(buttons(tree)[0].attrs.disabled, false);
});

test('사진을 넣을 장이 없어졌으면(고르는 사이에 지워짐) 넣을 수 없다고 알리고 [넣기]를 끈다', () => {
	const tree = stockPreviewView(photo(1), { ...idle, canInsert: false }, actions);

	assert.equal(buttons(tree)[0].attrs.disabled, true);
	assert.ok(texts(tree).some((text) => text.startsWith('사진을 넣을 장을 찾지 못했어요.')));
});

// ── Pixabay가 준 글자와 주소 ──

test('작가 링크와 사진 페이지 링크는 https://pixabay.com/ 으로 시작할 때만 링크이고, 아니면 글자만 남는다', () => {
	const bad = ['https://evil.example/users/1/', 'http://pixabay.com/users/1/', 'https://pixabay.com.evil.example/', 'https://pixabay.com',
		'javascript:alert(1)', ' https://pixabay.com/users/1/', '//pixabay.com/users/1/', '', null, undefined, 817];
	for (const address of bad) {
		const tree = stockPreviewView(photo(1, { authorUrl: address, sourceUrl: address }), idle, actions);

		assert.deepEqual(links(tree), [], String(address));
		assert.ok(texts(tree).includes('blizniak'), '작가 이름은 글자로 남는다');
	}
});

test('작가 이름은 글자 그대로 들어간다(HTML로 해석하지 않는다)', () => {
	const hostile = '<img src=x onerror=alert(1)>';
	const trees = [
		stockResultsView(searched('cat', { available: true, photos: [photo(1, { authorName: hostile })] }), actions),
		stockPreviewView(photo(1, { authorName: hostile }), idle, actions),
	];

	for (const tree of trees) {
		assert.ok(texts(tree).includes(hostile));
		assert.equal(imgs(tree).length, 1, '사진의 <img> 하나뿐이다');
	}
});

test('작가 이름이 없으면 이름 자리를 비우지 않고 Pixabay라고만 적는다', () => {
	const nameless = photo(1, { authorName: '' });

	assert.deepEqual(texts(byClass(stockResultsView(searched('cat', { available: true, photos: [nameless] }), actions), 'stock-tile')[0]), ['Pixabay']);
	assert.ok(texts(stockPreviewView(nameless, idle, actions)).some((text) => text.includes('"Image from Pixabay"')));
});

test('그린 트리는 toDom을 그대로 통과한다(인라인 스타일과 문자열 이벤트가 없다)', () => {
	const doc = fakeDocument();

	assert.doesNotThrow(() => toDom(stockSearchView('cat'), doc));
	assert.doesNotThrow(() => toDom(stockResultsView(searched('cat', found(20)), actions), doc));
	assert.doesNotThrow(() => toDom(stockPreviewView(photo(1), idle, actions), doc));
});

test('상태를 만드는 함수들은 받은 상태를 바꾸지 않는다', () => {
	const stock = deepFreeze({ ...searched('cat', found(20)), imported: undefined });

	assert.doesNotThrow(() => {
		searchStarted(stock, 'dog');
		searchFinished(moreStarted(stock), 2, deepFreeze(found(20, 21)));
		searchFailed(stock, new ApiError(0));
		stockResultsView(stock, actions);
	});
});
