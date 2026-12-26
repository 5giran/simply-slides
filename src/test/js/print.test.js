import assert from 'node:assert/strict';
import { test } from 'node:test';

import { printView } from '../../main/resources/static/js/print.js';
import { byClass, deepFreeze, elements, texts } from './support.js';

// 인쇄용 조회(GET /api/print)의 응답 모양. 이미지 주소는 크기별로 온다(1920 이하).
const deck = deepFreeze({
	title: '분기 보고',
	slides: [
		{ id: 1, position: 0, layout: 'FRONT_COVER', content: { title: '3분기 성과' } },
		{ id: 3, position: 1, layout: 'FULL_PHOTO', content: { image: { imageId: 7 }, caption: '<script>alert(1)</script>' } },
		{ id: 4, position: 2, layout: 'STATEMENT', content: { text: '한 장에 하나의 강조' } },
		{ id: 2, position: 3, layout: 'BACK_COVER', content: { message: '감사합니다' } },
	],
	images: [{ id: 7, status: 'READY', width: 1920, height: 1080, dominantColor: '#336699', variants: [{ width: 480, url: 'https://img.example.com/abc/480.webp' }, { width: 1920, url: 'https://img.example.com/abc/1920.webp' }] }],
});

test('슬라이드 한 장이 한 쪽이고, 순서는 받은 그대로다', () => {
	const tree = printView(deck);

	const pages = byClass(tree, 'print__page');
	assert.equal(pages.length, deck.slides.length);
	assert.deepEqual(pages.map((page) => byClass(page, 'slide')[0].attrs['data-layout']), ['FRONT_COVER', 'FULL_PHOTO', 'STATEMENT', 'BACK_COVER']);
	// 쪽마다 슬라이드는 하나다.
	pages.forEach((page) => assert.equal(byClass(page, 'slide').length, 1));
});

test('사진 <img>에는 주소가 없다. 화면에 붙는 순간 브라우저가 WebP를 받지 않게, 크기별 주소는 data-photo에 떼어 둔다', () => {
	const images = elements(printView(deck)).filter((node) => node.tag === 'img');

	assert.equal(images.length, 1);
	assert.equal(images[0].attrs.loading, null);
	assert.equal('src' in images[0].attrs, false);
	assert.equal('srcset' in images[0].attrs, false);
	assert.equal('sizes' in images[0].attrs, false);
	assert.equal(images[0].attrs['data-photo'], 'https://img.example.com/abc/480.webp 480w, https://img.example.com/abc/1920.webp 1920w');
	// 자리와 대표 색은 그대로다.
	assert.equal(images[0].attrs.cssVars['--image-color'], '#336699');
});

test('편집용 표시(자리 안내, 추가 버튼, 누를 수 있는 칸)는 그리지 않는다', () => {
	const tree = printView(deck);

	assert.equal(elements(tree).some((node) => 'data-field' in node.attrs || 'data-image' in node.attrs), false);
	assert.equal(byClass(tree, 'slide-add').length, 0);
	assert.equal(byClass(tree, 'is-empty').length, 0);
});

test('슬라이드 글자는 문자열 그대로 들어간다(HTML로 해석하지 않는다)', () => {
	const tree = printView(deck);

	assert.ok(texts(tree).includes('<script>alert(1)</script>'));
	assert.equal(elements(tree).some((node) => node.tag === 'script'), false);
});

test('가져온 사진의 출처 표기는 PDF에서도 눌리는 링크다. 올린 사진에는 없다', () => {
	const credited = { ...deck, images: [{ ...deck.images[0], source: 'PIXABAY', authorName: 'blizniak', authorUrl: 'https://pixabay.com/users/817/', sourceUrl: 'https://pixabay.com/photos/flower-113735/' }] };

	const links = elements(printView(credited)).filter((node) => node.tag === 'a');

	assert.deepEqual(links.map((node) => [texts(node).join(''), node.attrs.href]), [
		['blizniak', 'https://pixabay.com/users/817/'],
		['Pixabay', 'https://pixabay.com/photos/flower-113735/'],
	]);
	assert.equal(byClass(printView(credited), 'slide__credit').length, 1);
	assert.equal(byClass(printView(deck), 'slide__credit').length, 0);
});
