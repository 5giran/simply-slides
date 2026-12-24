import assert from 'node:assert/strict';
import { test } from 'node:test';

import {
	SLOT_RATIOS, coverCrop, imageBox, imageMap, imageRatio, imageSources, pixabayLink, safeColor, safeImageUrl, shownCrop,
} from '../../main/resources/static/js/image-fit.js';
import { deepFreeze } from './support.js';

const BASE = 'http://localhost:9000/images/3f2a';

function ready(widths = [480, 1080, 1920], extra = {}) {
	return deepFreeze({
		id: 7,
		status: 'READY',
		width: 4000,
		height: 3000,
		dominantColor: '#3a5f7d',
		variants: widths.map((width) => ({ width, url: `${BASE}/${width}.webp` })),
		...extra,
	});
}

const close = (actual, expected, message) => assert.ok(Math.abs(actual - expected) < 1e-5, `${message ?? ''} ${actual} ≠ ${expected}`);

// ── 주소 고르기 ──

test('크기별 주소로 srcset을 만들고, 칸이 화면에서 차지하는 폭을 sizes에 적는다', () => {
	const full = imageSources(ready(), 'full-photo', 100);

	assert.equal(full.srcset, `${BASE}/480.webp 480w, ${BASE}/1080.webp 1080w, ${BASE}/1920.webp 1920w`);
	assert.equal(full.sizes, '100vw');
	assert.equal(full.src, `${BASE}/1080.webp`);
	assert.equal(full.width, 4000);
	assert.equal(full.height, 3000);
});

test('sizes는 칸과 화면에 따라 달라진다(사진+글은 슬라이드의 절반, 썸네일은 화면의 절반)', () => {
	assert.equal(imageSources(ready(), 'photo-text', 100).sizes, '50vw');
	assert.equal(imageSources(ready(), 'photo-text', 50).sizes, '25vw');
	assert.equal(imageSources(ready(), 'member', 100).sizes, '16vw');
	assert.equal(imageSources(ready(), 'cover', 50).sizes, '50vw');
});

test('원본이 작아 크기가 하나뿐인 이미지도 그린다', () => {
	const sources = imageSources(ready([320], { width: 320, height: 240 }), 'full-photo');

	assert.equal(sources.srcset, `${BASE}/320.webp 320w`);
	assert.equal(sources.src, `${BASE}/320.webp`);
});

test('크기가 순서 없이 와도 작은 것부터 적는다', () => {
	assert.equal(imageSources(ready([1920, 480]), 'cover').srcset, `${BASE}/480.webp 480w, ${BASE}/1920.webp 1920w`);
});

test('처리 중이거나 실패한 이미지, 주소가 없는 이미지는 그리지 않는다', () => {
	assert.equal(imageSources({ id: 1, status: 'PROCESSING' }, 'cover'), null);
	assert.equal(imageSources({ id: 1, status: 'FAILED', failureReason: 'DECODE_FAILED' }, 'cover'), null);
	assert.equal(imageSources({ id: 1, status: 'READY', variants: [] }, 'cover'), null);
	assert.equal(imageSources(undefined, 'cover'), null);
});

test('http(s) 절대 주소가 아니거나 공백·쉼표가 든 주소는 버린다', () => {
	assert.equal(safeImageUrl('https://img.example.com/a/480.webp'), 'https://img.example.com/a/480.webp');
	for (const bad of ['javascript:alert(1)', 'data:image/png;base64,AAAA', '/images/a.webp', 'https://a.example/x.webp 1w, https://evil.example/y 9999w', 'https://a.example/x,y.webp', '', null, 42]) {
		assert.equal(safeImageUrl(bad), null, String(bad));
	}

	const image = ready([480], { variants: [{ width: 480, url: `${BASE}/480.webp` }, { width: 1080, url: 'javascript:alert(1)' }, { width: '1920', url: `${BASE}/1920.webp` }] });
	assert.equal(imageSources(image, 'cover').srcset, `${BASE}/480.webp 480w`);
	assert.equal(imageSources(ready([480], { variants: [{ width: 480, url: 'javascript:alert(1)' }] }), 'cover'), null);
});

test('Pixabay 링크는 https://pixabay.com/ 으로 시작할 때만 쓴다', () => {
	assert.equal(pixabayLink('https://pixabay.com/users/817/'), 'https://pixabay.com/users/817/');
	assert.equal(pixabayLink('https://pixabay.com/'), 'https://pixabay.com/');
	const bad = [
		'http://pixabay.com/users/817/', // https가 아니다
		'https://pixabay.com', // 끝의 /가 없으면 뒤에 무엇이든 붙을 수 있다
		'https://pixabay.com.evil.example/', 'https://evilpixabay.com/', 'https://cdn.pixabay.com/photo/a.jpg',
		'https://evil.example/https://pixabay.com/', ' https://pixabay.com/', 'HTTPS://PIXABAY.COM/', '//pixabay.com/', '/users/817/',
		'javascript:alert(1)', 'data:text/html,x', '', null, undefined, 817, {},
	];
	for (const address of bad) {
		assert.equal(pixabayLink(address), null, String(address));
	}
});

test('가로세로가 정수가 아니면 width·height를 넣지 않는다', () => {
	const sources = imageSources(ready([480], { width: '4000" onload="x', height: 3000 }), 'cover');

	assert.equal('width' in sources, false);
	assert.equal('height' in sources, false);
	assert.equal(imageRatio({ width: 0, height: 10 }), null);
	assert.equal(imageRatio({ width: 1600, height: 900 }), 1600 / 900);
});

test('대표 색은 #rrggbb만 받는다', () => {
	assert.equal(safeColor('#3A5F7D'), '#3a5f7d');
	for (const bad of ['red', '#fff', '#3a5f7d; background: url(https://evil.example)', 'rgb(1,2,3)', null, 0x3a5f7d]) {
		assert.equal(safeColor(bad), null, String(bad));
	}
});

test('이미지 목록을 ID로 찾는 Map으로 바꾼다', () => {
	const map = imageMap([{ id: 3, status: 'READY' }, { id: 9, status: 'FAILED' }]);

	assert.equal(map.get(9).status, 'FAILED');
	assert.equal(imageMap(undefined).size, 0);
});

// ── 보일 영역 ↔ 칸 안의 자리 ──

const IMAGE_RATIOS = [4 / 3, 3 / 4, 16 / 9, 1, 3, 1 / 3];

// 칸을 꽉 채우는 영역을 남는 방향의 시작(0)·가운데(0.5)·끝(1)에 둔 것.
const POSITIONS = [0, 0.5, 1];
function coverAt(position, ratio, slotRatio) {
	const cover = coverCrop(ratio, slotRatio);
	return { ...cover, x: (1 - cover.width) * position, y: (1 - cover.height) * position };
}

test('칸을 꽉 채우는 영역은 원본 안에 있고 칸과 같은 비율이고 가운데에 있다', () => {
	for (const slotRatio of Object.values(SLOT_RATIOS)) {
		for (const ratio of IMAGE_RATIOS) {
			const crop = coverCrop(ratio, slotRatio);

			assert.ok(crop.x >= 0 && crop.y >= 0 && crop.width > 0 && crop.height > 0, JSON.stringify(crop));
			assert.ok(crop.x + crop.width <= 1 + 1e-9 && crop.y + crop.height <= 1 + 1e-9, JSON.stringify(crop));
			close((crop.width * ratio) / crop.height, slotRatio, '영역의 비율');
			close(crop.x * 2 + crop.width, 1, '좌우 가운데');
			close(crop.y * 2 + crop.height, 1, '위아래 가운데');
			// 한쪽은 원본을 다 쓴다(이보다 큰 영역은 없다)
			assert.ok(Math.abs(crop.width - 1) < 1e-9 || Math.abs(crop.height - 1) < 1e-9, JSON.stringify(crop));
		}
	}
});

test('한쪽 끝에 붙인 영역을 그리면 그쪽 가장자리가 칸에 맞는다(넣은 값이 그린 위치와 같다)', () => {
	for (const slotRatio of Object.values(SLOT_RATIOS)) {
		for (const ratio of IMAGE_RATIOS) {
			if (Math.abs(ratio - slotRatio) < 1e-9) {
				continue;
			}
			const [start, size] = ratio > slotRatio ? ['x', 'width'] : ['y', 'height'];
			const boxOf = (position) => imageBox({ imageId: 1, crop: coverAt(position, ratio, slotRatio) }, ratio, slotRatio);

			// 시작: 이미지의 왼쪽(위) 끝이 칸의 왼쪽(위) 끝에 온다
			close(boxOf(0)[start], 0, 'start');
			// 끝: 이미지의 오른쪽(아래) 끝이 칸의 오른쪽(아래) 끝에 온다
			close(boxOf(1)[start] + boxOf(1)[size], 1, 'end');
			// 가운데: 양쪽으로 같은 만큼 넘친다
			close(-boxOf(0.5)[start], boxOf(0.5)[start] + boxOf(0.5)[size] - 1, 'center');
		}
	}
});

test('채우기는 칸을 빈틈없이 덮고 이미지 비율을 지킨다', () => {
	for (const [kind, slotRatio] of Object.entries(SLOT_RATIOS)) {
		for (const ratio of IMAGE_RATIOS) {
			for (const position of POSITIONS) {
				const box = imageBox({ imageId: 1, fit: 'COVER', crop: coverAt(position, ratio, slotRatio) }, ratio, slotRatio);

				assert.ok(box.x <= 1e-6 && box.y <= 1e-6 && box.x + box.width >= 1 - 1e-6 && box.y + box.height >= 1 - 1e-6, `${kind} ${JSON.stringify(box)}`);
				close((box.width * slotRatio) / box.height, ratio, `${kind} 상자의 비율`);
			}
		}
	}
});

test('영역을 정하지 않으면 가운데 기준으로 채운다', () => {
	const ratio = 4 / 3;
	const slotRatio = SLOT_RATIOS['full-photo'];

	assert.deepEqual(imageBox({ imageId: 1 }, ratio, slotRatio), imageBox({ imageId: 1, crop: coverCrop(ratio, slotRatio) }, ratio, slotRatio));
});

test('전체 보이기는 이미지 전체를 칸 안 가운데에 둔다', () => {
	for (const slotRatio of Object.values(SLOT_RATIOS)) {
		for (const ratio of IMAGE_RATIOS) {
			// 전체 보이기에서는 저장된 영역을 쓰지 않는다
			const box = imageBox({ imageId: 1, fit: 'CONTAIN', crop: { x: 0, y: 0, width: 0.2, height: 0.2 } }, ratio, slotRatio);

			assert.ok(box.x >= 0 && box.y >= 0 && box.width <= 1 && box.height <= 1, JSON.stringify(box));
			assert.ok(Math.abs(box.width - 1) < 1e-6 || Math.abs(box.height - 1) < 1e-6, '한쪽은 칸에 꽉 찬다');
			close(box.x * 2 + box.width, 1, '좌우 가운데');
			close(box.y * 2 + box.height, 1, '위아래 가운데');
			close((box.width * slotRatio) / box.height, ratio, '상자의 비율');
		}
	}
});

test('확대한 영역(칸과 같은 비율의 작은 사각형)은 그 사각형이 칸을 꽉 채우게 그린다', () => {
	// 정사각형 이미지의 오른쪽 아래 1/4을 정사각형 칸에
	const box = imageBox({ imageId: 1, crop: { x: 0.5, y: 0.5, width: 0.5, height: 0.5 } }, 1, 1);

	assert.deepEqual(box, { x: -1, y: -1, width: 2, height: 2 });
});

test('다른 모양의 칸에서 만든 영역도 찌그러뜨리지 않고 영역의 가운데를 보여 준다', () => {
	const ratio = 3 / 2;
	// 16:9 칸에서 위쪽 기준으로 만든 영역을 정사각형 칸에 그린다
	const crop = coverAt(0, ratio, SLOT_RATIOS.cover);

	const box = imageBox({ imageId: 1, crop }, ratio, SLOT_RATIOS.member);

	close((box.width * SLOT_RATIOS.member) / box.height, ratio, '상자의 비율');
	// 칸의 가운데(0.5)에 영역의 가운데가 온다
	close((0.5 - box.x) / box.width, crop.x + crop.width / 2, '가로 가운데');
	close((0.5 - box.y) / box.height, crop.y + crop.height / 2, '세로 가운데');
});

test('범위를 벗어난 영역이나 숫자가 아닌 값은 버리고 가운데로 그린다', () => {
	const center = imageBox({ imageId: 1 }, 2, 1);

	for (const crop of [{ x: -0.1, y: 0, width: 0.5, height: 1 }, { x: 0.8, y: 0, width: 0.5, height: 1 }, { x: 0, y: 0, width: 0, height: 1 }, { x: '0', y: 0, width: 0.5, height: 1 }, { x: 0, y: 0, width: NaN, height: 1 }, 'x']) {
		assert.deepEqual(imageBox({ imageId: 1, crop }, 2, 1), center, JSON.stringify(crop));
	}
});

test('이미지의 가로세로를 모르면 칸에 꽉 찬 상자로 그린다', () => {
	assert.deepEqual(imageBox({ imageId: 1, fit: 'CONTAIN' }, null, 1), { x: 0, y: 0, width: 1, height: 1 });
});

test('지금 보이는 영역: 저장된 영역이 없거나 쓸 수 없으면 가운데, 있으면 그 영역이다', () => {
	const ratio = 4 / 3;
	const slotRatio = SLOT_RATIOS.cover;
	const saved = { x: 0, y: 0.05, width: 1, height: 0.75 };

	assert.deepEqual(shownCrop(undefined, ratio, slotRatio), { x: 0, y: 0.125, width: 1, height: 0.75 });
	assert.deepEqual(shownCrop({ x: 0.8, y: 0, width: 0.5, height: 1 }, ratio, slotRatio), shownCrop(undefined, ratio, slotRatio));
	assert.deepEqual(shownCrop(saved, ratio, slotRatio), saved);
});

test('지금 보이는 영역은 항상 칸과 같은 비율이다(다른 모양의 칸에서 만든 영역은 가운데를 지키며 줄인다)', () => {
	const ratio = 4 / 3;
	// 16:9 칸에서 만든 영역을 사진+글 칸(8:9)에서 본다
	const made = { x: 0, y: 0.25, width: 1, height: 0.75 };

	const shown = shownCrop(made, ratio, SLOT_RATIOS['photo-text']);

	close((shown.width * ratio) / shown.height, SLOT_RATIOS['photo-text'], '영역의 비율');
	close(shown.x + shown.width / 2, made.x + made.width / 2, '가로 가운데');
	close(shown.y + shown.height / 2, made.y + made.height / 2, '세로 가운데');
	assert.ok(shown.x >= 0 && shown.y >= 0 && shown.x + shown.width <= 1 + 1e-9 && shown.y + shown.height <= 1 + 1e-9);
});
