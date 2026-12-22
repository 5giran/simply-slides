import assert from 'node:assert/strict';
import { test } from 'node:test';

import { toDom } from '../../main/resources/static/js/dom.js';
import { anchorCrop } from '../../main/resources/static/js/image-fit.js';
import { imagePanelView, panelItems, slidesUsingImage, unusedFailures, upsertImage } from '../../main/resources/static/js/image-panel.js';
import { byClass, deepFreeze, elements, fakeDocument, texts } from './support.js';

// 4:3 사진. 16:9 칸에서는 위아래가, 정사각형 칸에서는 좌우가 잘린다.
function ready(id, extra = {}) {
	return {
		id,
		status: 'READY',
		width: 4000,
		height: 3000,
		dominantColor: '#3a5f7d',
		variants: [{ width: 480, url: `https://img.example.com/${id}/480.webp` }, { width: 1080, url: `https://img.example.com/${id}/1080.webp` }],
		...extra,
	};
}

const noop = () => {};
const actions = { upload: noop, toggleStock: noop, pick: noop, selectField: noop, setFit: noop, setAnchor: noop, remove: noop };
const buttons = (tree) => elements(tree).filter((node) => node.tag === 'button');
const label = (node) => texts(node).join('');
const buttonOf = (tree, text) => buttons(tree).find((node) => label(node).startsWith(text));
const pressed = (tree) => buttons(tree).filter((node) => node.attrs['aria-pressed'] === 'true').map(label);

function model(extra = {}) {
	return deepFreeze({ slide: null, field: null, creating: null, images: [ready(1), ready(2)], uploads: [], failures: new Set(), ...extra });
}

const slideOf = (layout, content) => ({ id: 5, position: 1, layout, content });

// ── 목록 ──

test('처리 결과를 목록에 반영한다', () => {
	const images = deepFreeze([ready(1), { id: 2, status: 'PROCESSING' }]);

	const next = upsertImage(images, 2, ready(2));

	assert.deepEqual(next.map((image) => [image.id, image.status]), [[1, 'READY'], [2, 'READY']]);
});

test('같은 사진을 다시 올려 합쳐졌으면(응답의 id가 다름) 새 줄은 없애고 사진은 한 번만 남긴다', () => {
	const images = deepFreeze([ready(1), { id: 9, status: 'PROCESSING' }]);

	const next = upsertImage(images, 9, ready(1));

	assert.deepEqual(next.map((image) => image.id), [1]);
});

test('목록에 없던 이미지는 끝에 더한다', () => {
	assert.deepEqual(upsertImage([ready(1)], 3, { id: 3, status: 'PROCESSING' }).map((image) => image.id), [1, 3]);
});

test('격자에는 새로 올린 것부터, 올리는 중 → 처리 중 → 쓸 수 있는 사진 순서로 보인다', () => {
	const images = [ready(1), { id: 2, status: 'PROCESSING' }, ready(3)];
	const uploads = [{ key: 1, step: 'uploading' }, { key: 2, step: 'preparing' }, { key: 3, step: 'queued' }];

	const { tiles } = panelItems(images, uploads, new Set());

	assert.deepEqual(tiles.map((tile) => tile.text ?? tile.image.id), ['대기 중', '줄이는 중', '올리는 중', '처리 중', 3, 1]);
});

test('실패한 것은 격자에 넣지 않고 이유를 문장으로 보여 준다', () => {
	const images = [ready(1), { id: 2, status: 'FAILED', failureReason: 'UNSUPPORTED_FORMAT' }, { id: 3, status: 'FAILED' }];
	const uploads = [{ key: 1, step: 'failed', message: '20MB보다 큰 사진은 올릴 수 없어요.' }];

	const { tiles, notices } = panelItems(images, uploads, new Set([2, 3]));

	assert.deepEqual(tiles.map((tile) => tile.image?.id), [1]);
	assert.equal(notices.length, 3);
	assert.equal(notices[0], '20MB보다 큰 사진은 올릴 수 없어요.');
	assert.match(notices[1], /JPEG, PNG, WebP/);
	assert.ok(notices.every((notice) => !/[A-Z]{2,}_/.test(notice)), '코드를 그대로 보여 주지 않는다');
});

test('주소만 받고 올리지 않은 이미지와 예전에 실패한 이미지는 보여 주지 않는다', () => {
	const images = [{ id: 1, status: 'UPLOADING' }, { id: 2, status: 'FAILED', failureReason: 'DECODE_FAILED' }];

	assert.deepEqual(panelItems(images, [], new Set()), { tiles: [], notices: [] });
});

// ── 패널 ──

test('출처 버튼: 사진 올리기와 무료 소재를 누를 수 있고, 처음에는 이 덱의 이미지가 보인다', () => {
	let toggled = 0;
	const tree = imagePanelView(model(), { ...actions, toggleStock: () => toggled++ });

	buttonOf(tree, '무료 소재').attrs.onclick({});

	assert.equal(toggled, 1);
	assert.equal(buttonOf(tree, '사진 올리기').attrs.disabled, undefined);
	assert.equal(buttonOf(tree, '무료 소재').attrs.disabled, undefined);
	assert.equal(label(buttonOf(tree, '무료 소재')), '무료 소재');
	assert.equal(buttonOf(tree, '무료 소재').attrs['aria-pressed'], 'false');
	assert.ok(texts(tree).includes('이 덱에서 쓴 이미지'));
});

test('무료 소재를 켜면 이 덱의 이미지와 지금 칸의 조정을 접고, 출처 버튼은 그대로 둔다', () => {
	const slide = slideOf('FULL_PHOTO', { image: { imageId: 1 } });
	const failed = { id: 3, status: 'FAILED', failureReason: 'DECODE_FAILED' };

	const tree = imagePanelView(model({ slide, field: 'image', images: [ready(1), failed], failures: new Set([3]), stockOpen: true }), actions);

	assert.equal(buttonOf(tree, '무료 소재').attrs['aria-pressed'], 'true');
	// 검색이 안 되는 동안에도 올리기로 갈 수 있다.
	assert.equal(buttonOf(tree, '사진 올리기').attrs.disabled, undefined);
	assert.equal(texts(tree).includes('이 덱에서 쓴 이미지'), false);
	assert.equal(byClass(tree, 'image-grid').length, 0);
	assert.equal(byClass(tree, 'image-notices').length, 0);
	assert.equal(byClass(tree, 'image-panel__group').length, 0);
});

test('무료 소재를 켜도 사진이 어디에 들어가는지는 계속 보인다(새 장 안내, 구성원 고르기)', () => {
	const team = slideOf('TEAM', { members: [{ name: '가' }, { name: '나' }] });

	assert.ok(texts(imagePanelView(model({ creating: '사진 꽉', stockOpen: true }), actions)).some((text) => text.startsWith('사진 꽉 장에 넣을 사진을')));
	assert.ok(buttonOf(imagePanelView(model({ slide: team, field: 'members.0.image', stockOpen: true }), actions), '나'));
});

test('쓸 수 있는 사진은 누르는 칸으로 그리고, 누르면 그 이미지의 ID를 넘긴다', () => {
	const picked = [];
	const tree = imagePanelView(model(), { ...actions, pick: (event, imageId) => picked.push(imageId) });

	const tiles = byClass(tree, 'image-tile');
	tiles.forEach((tile) => tile.attrs.onclick({}));

	assert.deepEqual(tiles.map((tile) => tile.tag), ['button', 'button']);
	assert.deepEqual(picked, [2, 1]);
	assert.equal(elements(tiles[0]).find((node) => node.tag === 'img').attrs.sizes, '33vw');
});

test('올리는 중이거나 처리 중인 사진은 누를 수 없다', () => {
	const tree = imagePanelView(model({ images: [{ id: 3, status: 'PROCESSING' }], uploads: [{ key: 1, step: 'uploading' }] }), actions);

	const tiles = byClass(tree, 'image-tile');

	assert.deepEqual(tiles.map((tile) => [tile.tag, label(tile)]), [['div', '올리는 중'], ['div', '처리 중']]);
});

test('올린 사진이 없으면 그렇다고 알려 준다', () => {
	assert.ok(texts(imagePanelView(model({ images: [] }), actions)).includes('아직 올린 사진이 없어요.'));
});

test('사진 칸이 없는 장에서는 사진을 고르면 바로 뒤에 사진 꽉 장이 만들어진다고 알려 준다', () => {
	const tree = imagePanelView(model({ slide: slideOf('STATEMENT', { text: '문장' }) }), actions);

	assert.ok(texts(tree).includes('이 장에는 사진 칸이 없어요. 사진을 고르면 바로 뒤에 사진 꽉 장이 만들어져요.'));
});

test('무료 소재를 보는 중에도 그 안내는 계속 보인다', () => {
	const tree = imagePanelView(model({ slide: slideOf('BIG_NUMBER', { number: '87%' }), stockOpen: true }), actions);

	assert.ok(texts(tree).some((text) => text.startsWith('이 장에는 사진 칸이 없어요.')));
});

test('사진 칸이 있는 장에서는 그 안내가 없다', () => {
	const tree = imagePanelView(model({ slide: slideOf('FULL_PHOTO', { image: { imageId: 1 } }), field: 'image' }), actions);

	assert.equal(texts(tree).some((text) => text.startsWith('이 장에는 사진 칸이 없어요.')), false);
});

test('새 장에 넣을 사진을 고르는 중이면 그렇게 알려 준다', () => {
	const tree = imagePanelView(model({ creating: '사진 꽉' }), actions);

	assert.ok(texts(tree).some((text) => text.startsWith('사진 꽉 장에 넣을 사진을')));
});

test('레이아웃을 바꾸려고 사진을 고르는 중이면 그렇게 알려 준다', () => {
	const tree = imagePanelView(model({ changing: '사진+글' }), actions);

	assert.ok(texts(tree).some((text) => text.startsWith('사진+글 레이아웃으로 바꾸려면 사진이 필요해요')));
});

test('칸에 사진이 있으면 표시 방식과 보일 위치를 고를 수 있고, 지금 값이 눌려 있다', () => {
	const slide = slideOf('FULL_PHOTO', { image: { imageId: 1 } });

	const tree = imagePanelView(model({ slide, field: 'image' }), actions);

	// 4:3 사진을 16:9 칸에 채우면 위아래가 잘린다 → 위/가운데/아래
	assert.deepEqual(buttons(byClass(tree, 'image-panel__group')[0]).map(label), ['채우기', '전체 보이기', '위', '가운데', '아래']);
	assert.deepEqual(pressed(byClass(tree, 'image-panel__group')[0]), ['채우기', '가운데']);
	// 지금 칸에 든 사진의 칸도 눌려 있다
	assert.deepEqual(byClass(tree, 'image-tile').map((tile) => tile.attrs['aria-pressed']), ['false', 'true']);
});

test('옆으로 긴 사진은 왼쪽/가운데/오른쪽으로 고르고, 저장된 영역의 기준점이 눌려 있다', () => {
	const images = [ready(1, { width: 4000, height: 1000 })];
	const slide = slideOf('FULL_PHOTO', { image: { imageId: 1, crop: anchorCrop('end', 4, 16 / 9) } });

	const tree = imagePanelView(model({ slide, field: 'image', images }), actions);

	assert.deepEqual(pressed(byClass(tree, 'image-panel__group')[0]), ['채우기', '오른쪽']);
});

test('전체 보이기에서는 잘리는 곳이 없어 보일 위치를 고르지 않는다', () => {
	const slide = slideOf('PHOTO_TEXT', { image: { imageId: 1, fit: 'CONTAIN' }, text: '글' });

	const tree = imagePanelView(model({ slide, field: 'image' }), actions);

	assert.deepEqual(buttons(byClass(tree, 'image-panel__group')[0]).map(label), ['채우기', '전체 보이기']);
	assert.deepEqual(pressed(byClass(tree, 'image-panel__group')[0]), ['전체 보이기']);
});

test('버튼을 누르면 고른 표시 방식과 기준점을 넘긴다', () => {
	const calls = [];
	const slide = slideOf('FULL_PHOTO', { image: { imageId: 1 } });
	const tree = imagePanelView(model({ slide, field: 'image' }), { ...actions, setFit: (fit) => calls.push(fit), setAnchor: (anchor) => calls.push(anchor) });

	buttonOf(tree, '전체 보이기').attrs.onclick();
	buttonOf(tree, '위').attrs.onclick();
	buttonOf(tree, '아래').attrs.onclick();

	assert.deepEqual(calls, ['CONTAIN', 'start', 'end']);
});

test('필수 칸의 사진은 뺄 수 없고, 선택 칸(표지 배경, 구성원 사진)은 뺄 수 있다', () => {
	const has = (layout, content, field) => buttonOf(imagePanelView(model({ slide: slideOf(layout, content), field }), actions), '사진 빼기') !== undefined;

	assert.equal(has('FULL_PHOTO', { image: { imageId: 1 } }, 'image'), false);
	assert.equal(has('PHOTO_TEXT', { image: { imageId: 1 }, text: '글' }, 'image'), false);
	assert.equal(has('FRONT_COVER', { title: '제목', image: { imageId: 1 } }, 'image'), true);
	assert.equal(has('TEAM', { members: [{ name: '가', image: { imageId: 1 } }] }, 'members.0.image'), true);
});

test('구성원 페이지는 누구의 사진인지 고르고, 표시 방식은 고르지 않는다(채우기 고정)', () => {
	const selected = [];
	const slide = slideOf('TEAM', { members: [{ name: '김하나', image: { imageId: 1 } }, { name: '이두리' }] });

	const tree = imagePanelView(model({ slide, field: 'members.0.image' }), { ...actions, selectField: (field) => selected.push(field) });
	buttonOf(tree, '이두리').attrs.onclick();

	assert.deepEqual(pressed(byClass(tree, 'image-panel__group')[0]), ['김하나']);
	assert.deepEqual(selected, ['members.1.image']);
	assert.equal(buttonOf(tree, '채우기'), undefined);
	// 4:3 사진을 정사각형 칸에 채우면 좌우가 잘린다
	assert.ok(buttonOf(tree, '왼쪽') && buttonOf(tree, '오른쪽'));
});

test('사진이 없는 칸에서는 고칠 것이 없다(고르기만 한다)', () => {
	const tree = imagePanelView(model({ slide: slideOf('FRONT_COVER', { title: '제목' }), field: 'image' }), actions);

	assert.equal(byClass(tree, 'image-panel__preview').length, 0);
	assert.equal(buttonOf(tree, '채우기'), undefined);
});

test('미리보기는 같은 그리기 모듈로 지금 장을 그린다', () => {
	const slide = slideOf('FULL_PHOTO', { image: { imageId: 1 }, caption: '현장' });

	const [preview] = byClass(imagePanelView(model({ slide, field: 'image' }), actions), 'image-panel__preview');

	assert.equal(byClass(preview, 'slide').length, 1);
	assert.equal(elements(preview).filter((node) => node.tag === 'img').length, 1);
	assert.equal(elements(preview).filter((node) => 'data-field' in node.attrs).length, 0);
});

test('패널의 트리는 toDom의 검사를 그대로 통과한다', () => {
	const slide = slideOf('FULL_PHOTO', { image: { imageId: 1 } });
	const images = [ready(1), ready(2, { dominantColor: 'red' }), { id: 3, status: 'PROCESSING' }];

	assert.doesNotThrow(() => toDom(imagePanelView(model({ slide, field: 'image', images, uploads: [{ key: 1, step: 'waiting' }] }), actions), fakeDocument()));
});

// ── 지우기 ──

test('이미지를 쓰는 장의 번호를 순서대로 찾는다(표지 배경, 사진 칸, 구성원 사진)', () => {
	const slides = deepFreeze([
		{ id: 1, position: 0, layout: 'FRONT_COVER', content: { title: '제목', image: { imageId: 7 } } },
		{ id: 2, position: 1, layout: 'STATEMENT', content: { text: '문장' } },
		{ id: 3, position: 2, layout: 'TEAM', content: { members: [{ name: '가' }, { name: '나', image: { imageId: 7, fit: 'COVER' } }] } },
		{ id: 4, position: 3, layout: 'FULL_PHOTO', content: { image: { imageId: 8 } } },
		{ id: 5, position: 4, layout: 'BACK_COVER', content: { message: '끝' } },
	]);

	assert.deepEqual(slidesUsingImage(slides, 7), [1, 3]);
	assert.deepEqual(slidesUsingImage(slides, 8), [4]);
	assert.deepEqual(slidesUsingImage(slides, 9), []);
});

test('조용히 지울 것은 실패했고 어느 장도 쓰지 않는 이미지뿐이다', () => {
	const images = deepFreeze([ready(1), { id: 2, status: 'FAILED', failureReason: 'DECODE_FAILED' }, { id: 3, status: 'FAILED' }, { id: 4, status: 'UPLOADING' }, { id: 5, status: 'PROCESSING' }]);
	const slides = deepFreeze([{ id: 1, position: 0, layout: 'FRONT_COVER', content: { title: '제목', image: { imageId: 3 } } }]);

	assert.deepEqual(unusedFailures(images, slides), [2]);
});

test('사진 칸에는 길게 눌러 지울 이미지의 ID가 적혀 있고, 지우는 방법을 글자로 알려 준다', () => {
	const tree = imagePanelView(model(), actions);

	assert.deepEqual(byClass(tree, 'image-tile').map((tile) => tile.attrs['data-image-id']), ['2', '1']);
	assert.ok(texts(tree).some((text) => text.includes('길게 누르면 지울 수 있어요')));
});

test('지울 사진이 없으면 지우는 방법도 보여 주지 않고, 누를 수 없는 칸에는 ID를 적지 않는다', () => {
	const tree = imagePanelView(model({ images: [{ id: 3, status: 'PROCESSING' }] }), actions);

	assert.equal(texts(tree).some((text) => text.includes('길게 누르면')), false);
	assert.deepEqual(byClass(tree, 'image-tile').map((tile) => tile.attrs['data-image-id']), [undefined]);
});
