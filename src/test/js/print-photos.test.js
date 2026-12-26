import assert from 'node:assert/strict';
import { test } from 'node:test';

import { h } from '../../main/resources/static/js/dom.js';
import { hasTransparency, holdPhotos, photoCandidates, pickLosslessPhoto, pickPhoto } from '../../main/resources/static/js/print-photos.js';
import { deepFreeze } from './support.js';

const PHOTO = 'https://img.example.com/abc/480.webp 480w, https://img.example.com/abc/1080.webp 1080w, https://img.example.com/abc/1920.webp 1920w';

test('holdPhotos: 사진 <img>의 주소를 data-photo로 옮기고 나머지 속성과 다른 요소는 그대로 둔다', () => {
	const tree = deepFreeze(h('div', { class: 'slide' }, [
		h('img', { class: 'image-slot__img', sizes: '100vw', srcset: PHOTO, src: 'https://img.example.com/abc/1080.webp', width: 1920, height: 1080 }),
		h('p', {}, ['글자']),
	]));

	const held = holdPhotos(tree);

	assert.deepEqual(held.children[0].attrs, { class: 'image-slot__img', width: 1920, height: 1080, 'data-photo': PHOTO });
	assert.deepEqual(held.children[1], tree.children[1]);
	assert.equal(held.attrs.class, 'slide');
});

test('photoCandidates: data-photo를 크기별 주소 목록으로 읽는다(작은 것부터)', () => {
	assert.deepEqual(photoCandidates(PHOTO), [
		{ url: 'https://img.example.com/abc/480.webp', width: 480 },
		{ url: 'https://img.example.com/abc/1080.webp', width: 1080 },
		{ url: 'https://img.example.com/abc/1920.webp', width: 1920 },
	]);
	assert.deepEqual(photoCandidates('https://img.example.com/abc/300.webp 300w'), [{ url: 'https://img.example.com/abc/300.webp', width: 300 }]);
});

test('pickPhoto: 필요한 폭 이상에서 가장 작은 것을 고른다', () => {
	const candidates = photoCandidates(PHOTO);

	// 사진 꽉(화면 폭 전체)은 1920, 여섯 명이 든 구성원 장의 사진(화면 폭의 9%)은 480.
	assert.equal(pickPhoto(candidates, 1920).width, 1920);
	assert.equal(pickPhoto(candidates, 173).width, 480);
	assert.equal(pickPhoto(candidates, 480).width, 480);
	assert.equal(pickPhoto(candidates, 481).width, 1080);
});

test('pickPhoto: 필요한 폭만큼 큰 것이 없으면(원본이 작다) 가장 큰 것을 고른다', () => {
	// 채우기에서 옆으로 긴 사진은 칸보다 넓게 그려져서 필요한 폭이 1920을 넘을 수 있다.
	assert.equal(pickPhoto(photoCandidates(PHOTO), 3413).width, 1920);
	// Pixabay 사진은 1920 크기가 없다.
	assert.equal(pickPhoto(photoCandidates(PHOTO).slice(0, 2), 1920).width, 1080);
});

test('pickLosslessPhoto: JPEG으로 바꾸지 못하는 사진은 1080을 넘지 않는 크기로 고른다', () => {
	const candidates = photoCandidates(PHOTO);

	// 사진 꽉 칸(필요한 폭 1920)이어도 1080이다.
	assert.equal(pickLosslessPhoto(candidates, 1920).width, 1080);
	// 작은 칸은 그대로 작은 것을 쓴다.
	assert.equal(pickLosslessPhoto(candidates, 173).width, 480);
	// 1080 크기가 없으면(원본이 작다) 있는 것 가운데 가장 큰 것이다.
	assert.equal(pickLosslessPhoto(candidates.slice(0, 1), 1920).width, 480);
});

test('hasTransparency: 불투명하지 않은 픽셀이 하나라도 있으면 true다', () => {
	const opaque = new Uint8ClampedArray([10, 20, 30, 255, 40, 50, 60, 255]);
	const oneClear = new Uint8ClampedArray([10, 20, 30, 255, 40, 50, 60, 254]);

	assert.equal(hasTransparency(opaque), false);
	assert.equal(hasTransparency(oneClear), true);
	// 색 값이 255가 아닌 것은 투명과 상관없다(네 번째 바이트만 본다).
	assert.equal(hasTransparency(new Uint8ClampedArray([0, 0, 0, 255])), false);
});
